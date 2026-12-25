package com.xm5.connect.sync

import android.content.SharedPreferences
import android.os.SystemClock
import com.xm5.connect.data.SceneRuleEntity
import com.xm5.connect.model.*
import com.xm5.connect.rules.SceneRuleEngine
import com.xm5.connect.ui.model.labelZh
import com.xm5.connect.ui.media.SystemMediaController
import com.xm5.connect.ui.media.SystemMediaState
import com.xm5.connect.voice.VoiceAnnouncerManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.util.UUID

internal enum class Source { PC, PHONE, UNKNOWN, IDLE }

internal fun activeSource(
    phone: Boolean,
    computer: Boolean,
    known: Boolean,
    phoneMedia: Boolean = false,
    pcMedia: Boolean = false
): Source = when {
    // A Windows endpoint can have background sound while the XM5 plays Android media.
    phone && phoneMedia && !pcMedia -> Source.PHONE
    phone && computer -> Source.UNKNOWN
    phone -> Source.PHONE
    !known -> Source.UNKNOWN
    computer -> Source.PC
    else -> Source.IDLE
}

internal fun mediaTarget(source: Source, last: Source): Source =
    if (source == Source.UNKNOWN) Source.UNKNOWN else last

internal fun preferred(candidates: List<SceneRuleEntity>): SceneRuleEntity =
    candidates.minWith(compareBy({ it.priority }, { it.id }))

internal class AutomaticScenes(
    private val scope: CoroutineScope,
    private val scenes: SceneRuleEngine
) {
    private val simultaneous = mutableListOf<Pair<SceneRuleEntity, Boolean>>()
    private var batch: Job? = null

    fun cancel() {
        batch?.cancel()
        simultaneous.clear()
    }

    fun submit(rule: SceneRuleEntity, fromPhone: Boolean) {
        simultaneous.add(rule to fromPhone)
        if (batch?.isActive == true) return
        batch = scope.launch {
            delay(300)
            val winner = preferred(simultaneous.map { it.first })
            val phoneAction = simultaneous.any { it.first.id == winner.id && it.second }
            simultaneous.clear()
            scenes.applyShared(winner, phoneAction)
        }
    }
}

/** Only the authenticated, headset-bound session can deliver these messages. */
internal class SharedControls(
    private val scope: CoroutineScope,
    private val prefs: SharedPreferences,
    private val lan: LanSyncServer,
    private val media: SystemMediaController,
    private val phoneStreaming: StateFlow<String?>,
    private val headset: StateFlow<HeadphoneState>,
    private val scenes: SceneRuleEngine,
) {
    val pcPlaying = MutableStateFlow(false)
    val display = MutableStateFlow(media.mediaState.value)
    @Volatile private var online = false
    private var pcSeen = 0L
    private var pcOutputSince = Long.MAX_VALUE
    private var pcAudio = false
    private var pcMusic = false
    private var pcOutput = false
    private var pcVolume = 0
    private var pcTitle = ""
    private var last = if (prefs.getBoolean("lastMediaPC", false)) Source.PC else Source.PHONE
    private var previous: String? = null
    private var senderKey = ""
    private var senderTime = 0L
    private val pendingNotices = mutableMapOf<String, Job>()
    private var linkGeneration = 0
    private val automatic = AutomaticScenes(scope, scenes)
    private var linkedBefore = prefs.getBoolean("linkedBefore", false)
    private var offlineSince = 0L

    init {
        lan.features = { msg ->
            scope.launch(Dispatchers.Main.immediate) { receive(msg) }
        }
        scenes.coordinate = { rule ->
            if (!online) false else {
                scope.launch(Dispatchers.Main.immediate) { if (online) automatic.submit(rule, true) }
                true
            }
        }
        scope.launch {
            scenes.rules.collect { if (online) publishRules(it) }
        }
        scope.launch {
            while (isActive) {
                refresh()
                delay(300)
            }
        }
    }

    private fun receive(msg: JSONObject) {
        when (msg.optString("op")) {
            "joined" -> {
                online = true
                linkedBefore = true
                prefs.edit().putBoolean("linkedBefore", true).apply()
                previous = null
                publishRules(scenes.rules.value)
            }
            "left" -> {
                online = false
                offlineSince = SystemClock.elapsedRealtime()
                linkGeneration++
                if (pendingNotices.isNotEmpty()) {
                    pendingNotices.values.forEach { it.cancel() }
                    pendingNotices.clear()
                    VoiceAnnouncerManager.appendLog("电脑已断开，未确认的播报已取消")
                }
                pcAudio = false
                pcMusic = false
                pcSeen = 0L
                pcOutput = false
                pcOutputSince = Long.MAX_VALUE
                automatic.cancel()
                senderKey = ""
            }
            else -> if (!online) return
        }
        when (msg.optString("op")) {
            "noticeStatus" -> {
                val id = msg.optString("id")
                val timer = pendingNotices[id] ?: return
                when (msg.optString("status")) {
                    "queued" -> VoiceAnnouncerManager.appendLog("电脑 · 已排队")
                    "done", "failed" -> {
                        timer.cancel()
                        pendingNotices.remove(id)
                        if (msg.optString("status") == "done") {
                            VoiceAnnouncerManager.appendLog("电脑 · 已播报")
                        } else {
                            senderKey = ""
                            VoiceAnnouncerManager.appendLog("电脑 · 播报失败或已切换音源")
                        }
                    }
                }
            }
            "testNotice" -> if (source() == Source.PC) {
                consumeNotice("耳机协同播报测试。", "", "")
            }
            "pcAudio" -> {
                val output = msg.optBoolean("output")
                if (!output) pcOutputSince = Long.MAX_VALUE
                else if (!pcOutput || !fresh()) pcOutputSince = System.currentTimeMillis()
                pcOutput = output
                pcMusic = pcOutput && msg.optBoolean("playing")
                pcAudio = pcOutput && msg.optBoolean("audible")
                pcVolume = msg.optInt("volume").coerceIn(0,100)
                pcTitle = msg.optString("title").take(150)
                pcSeen = SystemClock.elapsedRealtime()
            }
            "media" -> if (msg.optString("target") == target().name) {
                control(msg.optString("action"), msg.optInt("value", -1))
            }
            "sceneRun" -> {
                val rule = scenes.rules.value.find { it.id == msg.optString("id") } ?: return
                if (msg.optBoolean("auto")) {
                    if (rule.enabled) automatic.submit(rule, false)
                } else {
                    scenes.applyShared(rule, false)
                }
            }
            "sceneMove" -> scenes.moveRule(msg.optString("id"), msg.optInt("step"))
            "sceneSave" -> saveScene(msg)
        }
        refresh()
    }

    private fun fresh() = online && pcSeen != 0L && SystemClock.elapsedRealtime() - pcSeen < 3200
    private fun localAudio() = phoneStreaming.value != null && !VoiceAnnouncerManager.isSpeaking.value
    private fun source() = activeSource(
        localAudio(), pcAudio || pcMusic, fresh(), media.mediaPlaying.value, pcMusic
    )
    private fun target(): Source {
        if (!online) return if (last == Source.PC && linkedBefore && !localAudio()) Source.UNKNOWN else Source.PHONE
        val dest = currentMedia()
        return if (dest == Source.PC && !pcOutput) Source.UNKNOWN else dest
    }

    private fun currentMedia(): Source {
        val active = source()
        return mediaTarget(active, when {
            active == Source.PHONE && media.mediaPlaying.value -> Source.PHONE
            active == Source.PC && pcMusic -> Source.PC
            else -> last
        })
    }

    private fun refresh() {
        val state = media.mediaState.value
        val phonePlaying = localAudio() && media.mediaPlaying.value
        val active = source()
        pcPlaying.value = active == Source.PC && pcMusic
        val music = currentMedia()
        if (music != Source.UNKNOWN && last != music) {
            last = music
            prefs.edit().putBoolean("lastMediaPC", music == Source.PC).apply()
        }
        val dest = target()
        val hp = headset.value
        val title = when (dest) {
            Source.PC -> pcTitle
            Source.PHONE -> hp.mediaTrackInfo?.trackAndArtist.orEmpty().take(150)
            else -> ""
        }
        val playing = if (dest == Source.PC) pcMusic else dest == Source.PHONE && phonePlaying
        val volume = if (dest == Source.PC) pcVolume else state.volumePercent
        display.value = state.copy(
            volumePercent = volume, isMusicActive = if (online) playing else state.isMusicActive,
            source = dest.name, activeSource = active.name, remoteTitle = if (dest == Source.PC) title else "",
            coordinated = online
        )
        if (!online) return
        val message = JSONObject().put("op","mediaState").put("target",dest.name)
            .put("phoneCodec", hp.phoneCodec.name)
            .put("lastPhoneCodec", hp.lastPhoneCodec.name)
            .put("active",active.name).put("playing",playing).put("volume",volume)
            .put("title",title).put("lyric",if (dest == Source.PHONE) hp.mediaTrackInfo?.lyric.orEmpty().take(150) else "")
        val encoded = message.toString()
        if (previous != encoded && lan.sendFeature(message)) previous = encoded
    }

    fun control(action: String, value: Int = -1) {
        if (action == "volume" && value !in 0..100) return
        when (target()) {
            Source.PC -> lan.sendFeature(JSONObject().put("op","mediaCommand").put("action",action).put("value",value))
            Source.PHONE -> when (action) {
                "toggle" -> media.playPause()
                "prev" -> media.previousTrack()
                "next" -> media.nextTrack()
                "volume" -> media.setVolumePercent(value)
                else -> return
            }
            else -> return
        }
    }

    // A temporary loss of the Sony settings socket must not suppress notifications
    // while the paired PC still confirms playback on this exact headset.
    fun canForwardAt(time: Long) = time >= pcOutputSince && pcOutput && source() == Source.PC

    fun canSpeakHere(): Boolean {
        if (online) return source() in listOf(Source.IDLE, Source.PHONE)
        if (!linkedBefore || localAudio()) return true
        val hp = headset.value
        val idle = hp.reportedPlaying == false && hp.connectedDevices.count { it.isConnected } == 1
        return idle && SystemClock.elapsedRealtime() - offlineSince >= 3000
    }

    // Called only after the phone has filtered and formatted the notification.
    fun consumeNotice(first: String, key: String, body: String): Boolean {
        if (!online) {
            if (canSpeakHere()) return false
            VoiceAnnouncerManager.appendLog("电脑协同离线，无法确认耳机音源")
            return true
        }
        when (source()) {
            Source.IDLE, Source.PHONE -> { senderKey = ""; return false }
            Source.UNKNOWN -> {
                // Allow brief handoffs and late heartbeats to settle, never replay across connections.
                val generation = linkGeneration
                scope.launch {
                    repeat(10) {
                        delay(150)
                        if (!online || linkGeneration != generation || !VoiceAnnouncerManager.config.value.enabled) return@launch
                        if (source() == Source.PC) {
                            sendNotice(first, key, body)
                            return@launch
                        }
                    }
                    VoiceAnnouncerManager.appendLog("未能确认电脑音源，已跳过播报")
                }
            }
            Source.PC -> sendNotice(first, key, body)
        }
        return true
    }

    private fun sendNotice(first: String, key: String, body: String) {
        val now = SystemClock.elapsedRealtime()
        val follow = key.isNotEmpty() && senderKey == key && now - senderTime <= 5000
        val id = UUID.randomUUID().toString()
        val sent = lan.sendFeature(JSONObject().put("op","announce")
            .put("id",id).put("text",(if (follow) body else first).take(500)))
        senderKey = if (sent) key else ""
        senderTime = now
        if (!sent) {
            VoiceAnnouncerManager.appendLog("电脑 · 发送失败，请检查协同连接")
            return
        }
        pendingNotices[id] = scope.launch {
            delay(90_000)
            if (pendingNotices.remove(id) != null) VoiceAnnouncerManager.appendLog("电脑 · 未收到播报结果")
        }
    }

    private fun publishRules(rules: List<SceneRuleEntity>) {
        lan.sendFeature(JSONObject().put("op","scenesBegin"))
        for (rule in rules.sortedWith(compareBy({it.priority},{it.id}))) {
            val msg = JSONObject().put("op","scene").put("id",rule.id).put("name",rule.title)
                .put("enabled",rule.enabled).put("priority",rule.priority).put("mode",rule.targetAmbientMode)
                .put("level",rule.targetAmbientLevel).put("focus",rule.targetFocusOnVoice)
                .put("eq",rule.targetEqPreset).put("chat",rule.enableSpeakToChat ?: JSONObject.NULL)
            if (!lan.sendFeature(msg)) return
        }
        lan.sendFeature(JSONObject().put("op","scenesEnd"))
    }

    private fun saveScene(msg: JSONObject) {
        val title = msg.optString("name").trim().take(48)
        if (title.isEmpty()) return
        val old = scenes.rules.value.firstOrNull { it.id == msg.optString("id") }
        if (old == null && msg.optString("id").isNotEmpty()) return
        val mode = AmbientSoundMode.entries.find { it.name == msg.optString("mode") } ?: return
        val eq = scenes.resolveEq(msg.optString("eq")) ?: return
        val level = msg.optInt("level").coerceIn(1,20)
        val chat = msg.opt("chat") as? Boolean
        val base = old ?: SceneRuleEntity("custom_${UUID.randomUUID()}",title,SceneRuleEngine.CATEGORY_SCENE,"MANUAL","","手动应用","",
            mode.name,level,false,eq.id,priority=(scenes.rules.value.maxOfOrNull { it.priority } ?: 0)+1)
        scenes.saveShared(base.copy(title=title, targetAmbientMode=mode.name, targetAmbientLevel=level,
            targetFocusOnVoice=msg.optBoolean("focus"), targetEqPreset=eq.id, enableSpeakToChat=chat,
            enabled=msg.optBoolean("enabled", base.enabled),
            actionSummary=mode.labelZh() + " · EQ " + eq.name))
    }
}
