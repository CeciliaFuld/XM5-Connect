package com.xm5.connect.ui.model

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.HeadphoneRepository
import com.xm5.connect.model.HeadphoneState
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class Preset(
    val id: String,
    val name: String,
    val builtin: EqPreset? = null,
    val curve: List<Int> = emptyList(),
    val hidden: Boolean = false
) {
    fun matches(state: HeadphoneState) =
        if (builtin != null) state.eqPreset == builtin
        else state.eqPreset == EqPreset.MANUAL && state.eqBands + state.clearBass == curve

    fun applyTo(repository: HeadphoneRepository, mark: (String?) -> Unit) {
        if (builtin != null) {
            mark(null)
            repository.setEqPreset(builtin)
        } else {
            mark(id)
            repository.setCustomEq(curve.take(5), curve.last(), useManual = true)
        }
    }
}

// Keep the picker's order even if the current preset has just been hidden.
internal fun List<Preset>.nextVisibleAfter(currentId: String): Preset? {
    val current = indexOfFirst { it.id == currentId }
    for (offset in 1..size) {
        val next = this[(current + offset) % size]
        if (!next.hidden && next.id != currentId) return next
    }
    return null
}

/**
 * One library for the picker, summary cards and paired desktop. Each entry has its
 * own revision, including deletions. Receiving a library never writes to the headset.
 */
internal class EqLibrary private constructor(context: Context) {
    companion object {
        private const val ACTIVE = "@active"
        private val customId = Regex("[0-9a-f]{32}|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val revision = Regex("[0-9]{13}-[0-9a-f]{32}")
        private var instance: EqLibrary? = null

        @Synchronized
        fun get(context: Context): EqLibrary =
            instance ?: EqLibrary(context.applicationContext).also { instance = it }
    }

    private val prefs = context.getSharedPreferences("eq_library", Context.MODE_PRIVATE)
    private val defaults = EqPreset.entries.map { Preset(it.name, it.labelZh(), it) }
    private val records = linkedMapOf<String, JSONObject>()
    @Volatile var publish: ((JSONObject) -> Unit)? = null
    var activeId by mutableStateOf<String?>(null)
        private set
    var entries by mutableStateOf(defaults)
        private set

    init {
        val migrated = prefs.contains("records")
        val key = if (migrated) "records" else "entries"
        val data = runCatching { JSONArray(prefs.getString(key, "[]")) }.getOrElse { JSONArray() }
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            if (!migrated) {
                val id = item.optString("id")
                val oldName = item.optString("name")
                val default = defaults.find { it.id == id }
                if (default != null && (oldName == default.name || oldName == legacyName(id))) {
                    if (!item.optBoolean("hidden")) continue
                    item.put("name", "")
                }
                item.put("rev", stamp(1))
            }
            if (validRecord(item)) records[item.getString("id")] = item
        }
        if (!migrated) {
            prefs.getString("active", null)?.takeIf { it in records && customId.matches(it) }?.let {
                records[ACTIVE] = JSONObject().put("id", ACTIVE).put("name", it).put("rev", stamp(1))
            }
        }
        refresh()
    }

    private fun legacyName(id: String) = when (id) {
        "MELLOW" -> "柔和"
        "VOCAL" -> "人声"
        "SPEECH" -> "演讲"
        else -> null
    }

    private fun stamp(ms: Long): String =
        ms.toString().padStart(13, '0') + "-" + UUID.randomUUID().toString().replace("-", "")

    private fun validRecord(item: JSONObject): Boolean {
        val id = item.opt("id") as? String ?: return false
        val rev = item.opt("rev") as? String ?: return false
        if (item.has("deleted") && item.opt("deleted") !is Boolean) return false
        if (item.has("hidden") && item.opt("hidden") !is Boolean) return false
        if (!revision.matches(rev) || rev.take(13).toLong() > System.currentTimeMillis() + 86_400_000) return false
        val name = item.opt("name") as? String ?: return false
        if (id == ACTIVE) return name.isEmpty() || customId.matches(name)
        if (name.length > 16 || name.any { it.isISOControl() }) return false
        if (defaults.any { it.id == id }) return !item.optBoolean("deleted")
        if (!customId.matches(id)) return false
        if (item.optBoolean("deleted")) return true
        val curve = item.optJSONArray("curve") ?: return false
        return name.isNotBlank() && curve.length() == 6 &&
            (0..5).all { (curve.opt(it) as? Int ?: 99) in -10..10 }
    }

    private fun refresh() {
        val items = defaults.map { original ->
            val record = records[original.id] ?: return@map original
            original.copy(name = record.optString("name").ifBlank { original.name },
                hidden = record.optBoolean("hidden"))
        }.toMutableList()
        for ((id, record) in records) {
            if (!customId.matches(id) || record.optBoolean("deleted")) continue
            val curve = record.getJSONArray("curve")
            items.add(Preset(id, record.getString("name"), curve = List(6) { curve.getInt(it) },
                hidden = record.optBoolean("hidden")))
        }
        entries = items
        activeId = records[ACTIVE]?.optString("name")?.takeIf { it.isNotBlank() }
        prefs.edit().putString("records", JSONArray(records.values.toList()).toString()).apply()
    }

    @Synchronized
    fun snapshot(): List<JSONObject> = records.values.toList()

    @Synchronized
    fun merge(item: JSONObject) {
        if (item.toString().length > 512 || !validRecord(item)) return
        val id = item.getString("id")
        val previous = records[id]?.optString("rev").orEmpty()
        if (item.getString("rev") <= previous) return
        records[id] = item
        refresh()
    }

    @Synchronized
    private fun change(record: JSONObject) {
        val id = record.getString("id")
        val previous = records[id]?.optString("rev")?.take(13)?.toLongOrNull() ?: 0L
        record.put("rev", stamp(maxOf(previous + 1, System.currentTimeMillis())))
        require(validRecord(record))
        records[id] = record
        refresh()
        publish?.invoke(record)
    }

    fun selected(state: HeadphoneState) =
        entries.firstOrNull { it.id == activeId && it.matches(state) }
            ?: entries.first { it.builtin == state.eqPreset }

    @Synchronized
    fun cycle(state: HeadphoneState, repository: HeadphoneRepository) {
        val next = entries.nextVisibleAfter(selected(state).id) ?: return
        next.applyTo(repository, ::mark)
    }

    fun mark(id: String?) {
        if (activeId != id) change(JSONObject().put("id", ACTIVE).put("name", id.orEmpty()))
    }

    fun put(item: Preset) {
        val name = if (item.name == item.builtin?.labelZh()) "" else item.name
        change(JSONObject().put("id", item.id).put("name", name)
            .put("hidden", item.hidden).put("curve", JSONArray(item.curve)))
    }

    fun delete(item: Preset) {
        if (activeId == item.id) mark(null)
        change(JSONObject().put("id", item.id).put("name", "").put("deleted", true))
    }

    fun restore() = defaults.filterNot { it in entries }.forEach(::put)
    fun canRestore() = entries.take(defaults.size) != defaults
    fun valid(name: String, id: String?) = name.length in 1..16 &&
        name.none { it.isISOControl() } &&
        (entries + defaults).none { it.id != id && it.name.equals(name, ignoreCase = true) }
}
