package com.xm5.connect.data

import android.content.Context
import android.bluetooth.BluetoothManager
import android.provider.Settings
import com.xm5.connect.canConnect
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AudioCodec
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.HeadphoneState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local Room-backed repository powering the Discover ("兴趣探索") tab and Phase 4 LAN session sync.
 */
class AnalyticsRepository internal constructor(
    private val dao: Xm5Dao,
    private val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val context: Context? = null,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    constructor(context: Context, scope: CoroutineScope) : this(
        context = context.applicationContext,
        ioScope = scope + Dispatchers.Default,
        dao = Xm5Database.getInstance(context.applicationContext).xm5Dao()
    )

    private val _snapshot = MutableStateFlow(SafeListeningCalculator.buildSnapshot(emptyList(), clock()))
    val snapshot: StateFlow<AnalyticsSnapshot> = _snapshot.asStateFlow()

    private val computers = context?.getSharedPreferences("xm5_history_sources", Context.MODE_PRIVATE)
    private val selected = MutableStateFlow(HistorySources(null))

    @android.annotation.SuppressLint("MissingPermission")
    private fun sourcesFor(address: String?): HistorySources {
        val app = context ?: return HistorySources(address)
        if (address == null) return HistorySources(null)
        val adapterName = runCatching {
            if (app.canConnect()) app.getSystemService(BluetoothManager::class.java)?.adapter?.name else null
        }.getOrNull()
        val phone = adapterName?.takeIf { it.isNotBlank() } ?: runCatching {
            Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME)
        }.getOrNull()
        return HistorySources(address, phone, computers?.getString(address, null))
    }

    fun selectHeadset(address: String?) { selected.value = sourcesFor(address) }

    internal fun bindComputer(address: String, name: String): HistorySources {
        if (name.isNotBlank() && name.length <= 255) {
            computers?.edit()?.putString(address, name.trim())?.apply()
        }
        val sources = sourcesFor(address)
        selected.update { if (it.headset == address) sources else it }
        return sources
    }

    private var observerJob: Job? = null
    @Volatile private var liveId: String? = null

    init {
        ioScope.launch {
            dao.observeAllSessions().combine(selected) { rows, sources ->
                sources.resolve(rows)
            }.collect { sessions ->
                _snapshot.value = SafeListeningCalculator.buildSnapshot(sessions, clock(), liveId = liveId)
            }
        }
    }

    /**
     * Deletes all listening sessions from the local Room database.
     */
    suspend fun clearAllSessions() {
        dao.clearAllSessions()
    }

    /**
     * Deletes only initial sample sessions while preserving real recorded sessions.
     */
    suspend fun clearSampleSessions() {
        dao.clearSampleSessions()
    }

    fun observeHeadphoneState(
        scope: CoroutineScope,
        stateFlow: kotlinx.coroutines.flow.Flow<HeadphoneState>,
        streamingPhone: StateFlow<String?>,
        pcPlaying: StateFlow<Boolean>,
        volumeProvider: () -> Int
    ): Job {
        observerJob?.cancel()
        val job = scope.launch(Dispatchers.IO) {
            val recorder = UsageRecorder()
            val readings = combine(stateFlow, streamingPhone, pcPlaying) { state, stream, pc ->
                recorder.read(state, stream, pc)
            }.distinctUntilChanged()
            val checkpoints = flow {
                while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                    emit(clock())
                    delay(15_000L)
                }
            }
            try {
                readings.combine(checkpoints) { reading, _ -> reading }.collect { reading ->
                    val rows = recorder.record(reading, clock(), volumeProvider())
                    liveId = if (reading == null) null else rows.last().id
                    if (rows.isNotEmpty()) dao.insertSessions(rows)
                }
            } finally {
                withContext(NonCancellable) {
                    liveId = null
                    val rows = recorder.record(null, clock(), volumeProvider())
                    if (rows.isNotEmpty()) dao.insertSessions(rows)
                }
            }
        }
        observerJob = job
        return job
    }

    /**
     * Exports a concise Simplified Chinese text summary of past 7d/30d listening minutes,
     * daily average, estimated Safe Listening weekly dose %, and unlocked badges.
     */
    fun exportListeningSummaryText(): String {
        return SafeListeningCalculator.formatListeningSummaryText(_snapshot.value)
    }

    companion object {
        /**
         * Encodes [sessions] to the Phase 4 LAN `session_sync` JSON payload schema.
         */
        fun encodeSessionSyncJson(
            sessions: List<ListeningSessionEntity>,
            device: String = "PHONE"
        ): String {
            val array = JSONArray()
            sessions.forEach { s ->
                array.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("startTimeMs", s.startTimeMs)
                        .put("endTimeMs", s.endTimeMs)
                        .put("durationMinutes", s.durationMinutes)
                        .put("ambientMode", s.ambientMode)
                        .put("codec", s.codec)
                        .put("eqPreset", s.eqPreset)
                        .put("avgVolumePercent", s.averageVolumePercent)
                )
            }
            return JSONObject()
                .put("device", device)
                .put("sessions", array)
                .toString()
        }

        /**
         * Parses a Phase 4 LAN `session_sync` JSON payload into [ListeningSessionEntity] items.
         */
        fun decodeSessionSyncJson(json: String): List<ListeningSessionEntity> {
            return runCatching {
                val trimmed = json.trim()
                val device: String
                val array: JSONArray
                if (trimmed.startsWith("[")) {
                    device = "PC"
                    array = JSONArray(trimmed)
                } else {
                    val obj = JSONObject(trimmed)
                    device = obj.optString("device", "PC").ifBlank { "PC" }
                    array = obj.optJSONArray("sessions") ?: JSONArray()
                }
                buildList {
                    for (i in 0 until array.length()) {
                        val item = array.optJSONObject(i) ?: continue
                        val start = item.optLong("startTimeMs", 0L)
                        val duration = item.optInt("durationMinutes", 0)
                        if (duration <= 0) continue
                        val end = item.optLong("endTimeMs", start + duration * 60_000L)
                        val id = item.optString("id", "").ifBlank {
                            "${device}_${start}_${duration}"
                        }
                        add(
                            ListeningSessionEntity(
                                id = id,
                                startTimeMs = start,
                                endTimeMs = end,
                                durationMinutes = duration,
                                ambientMode = item.optString("ambientMode", AmbientSoundMode.NOISE_CANCELING.name),
                                ambientLevel = item.optInt("ambientLevel", 0),
                                eqPreset = item.optString("eqPreset", EqPreset.MANUAL.name),
                                codec = item.optString("codec", AudioCodec.LDAC.name),
                                averageVolumePercent = item.optInt("avgVolumePercent", 60).coerceIn(0, 100),
                                sourceApp = item.optString("sourceApp", if (device == "PC") "Windows 音频" else "同步会话"),
                                sourceDevice = device,
                                multipointUsed = item.optBoolean("multipointUsed", false),
                                isSample = false
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}
