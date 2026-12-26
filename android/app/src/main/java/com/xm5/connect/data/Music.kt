package com.xm5.connect.data

import androidx.room.*
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

data class Song(val title: String, val artist: String, val album: String, val player: String)

// Keep in sync with desktop/music.py. Match the player only, never track metadata.
private val potPlayer = Regex(
    """(?:(?:(?:com|net)\.)?(?:daum|kakao)(?:\.android)?\.?)?potplayer(?:mini)?(?:x?(?:32|64|86)(?:bit)?)?"""
)
private val playerSeparators = Regex("[ ()_-]")

internal fun isPotPlayer(player: String): Boolean {
    val name = player.substringAfterLast('\\').substringAfterLast('/').substringAfterLast('!')
        .trim().lowercase().removeSuffix(".exe")
    return potPlayer.matches(name.replace(playerSeparators, ""))
}

// In QQ Music Bluetooth lyric mode TITLE is a lyric line and ARTIST is
// "track-artist". Never split a hyphenated artist on that evidence alone.
internal fun Song.qqTrack(albumArtist: String = ""): Song? {
    if (player != "QQ 音乐") return null
    val split = if (albumArtist.isNotBlank() && artist.endsWith("-$albumArtist"))
        artist.length - albumArtist.length - 1 else artist.indexOf('-')
    if (split <= 0) return null
    val track = artist.substring(0, split).trim()
    val singer = artist.substring(split + 1).trim()
    return if (track.isBlank() || singer.isBlank()) null else copy(title = track, artist = singer)
}

@Entity(tableName = "music_plays", indices = [Index("address", "startMs")])
data class MusicPlay(
    @PrimaryKey val id: String,
    val address: String,
    val source: String,
    val startMs: Long,
    val endMs: Long,
    @Embedded val song: Song
)

@Dao
interface MusicDao {
    @Query("SELECT * FROM music_plays WHERE address = :address AND id = :id LIMIT 1")
    suspend fun byId(address: String, id: String): MusicPlay?

    @Query("""SELECT DISTINCT title, artist, album, player FROM music_plays
        WHERE artist = :artist AND album != '' AND
        ((:album != '' AND album = :album AND title != :title) OR (:album = '' AND title = :title))
        LIMIT 32""")
    suspend fun relatedCovers(title: String, artist: String, album: String): List<Song>

    @Query("SELECT * FROM music_plays WHERE address = :address ORDER BY startMs DESC, id DESC")
    fun observe(address: String): Flow<List<MusicPlay>>

    @Query("SELECT * FROM music_plays WHERE address = :address AND source = 'PHONE'")
    fun phonePlays(address: String): Flow<List<MusicPlay>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveLocal(play: MusicPlay)

    // Earlier samples may already contain several short consecutive lyric lines.
    @Query("SELECT * FROM music_plays WHERE source = 'PHONE' AND player = 'QQ 音乐' AND artist LIKE '%-%' ORDER BY address, startMs")
    suspend fun lyricCandidates(): List<MusicPlay>

    @Transaction
    suspend fun repairLyrics() {
        val rows = lyricCandidates()
        var index = 0
        while (index < rows.size) {
            val first = rows[index]
            var end = index + 1
            while (end < rows.size && rows[end].address == first.address &&
                rows[end].startMs == rows[end - 1].endMs && rows[end].song.artist == first.song.artist &&
                rows[end].song.album == first.song.album) end++
            val group = rows.subList(index, end)
            if (group.size >= 3 && group.all { it.endMs - it.startMs <= 12000 } &&
                group.distinctBy { it.song.title }.size >= 3) {
                first.song.qqTrack()?.let { song -> group.forEach { saveLocal(it.copy(song = song)) } }
            }
            index = end
        }
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(play: MusicPlay)

    @Query("UPDATE music_plays SET endMs = :end WHERE id = :id AND address = :address AND endMs < :end")
    suspend fun extend(id: String, address: String, end: Long)

    @Transaction
    suspend fun save(plays: List<MusicPlay>) {
        for (play in plays) {
            insert(play)
            extend(play.id, play.address, play.endMs)
        }
    }
}

// A checkpoint extends one play. Track changes and long gaps always start a new row.
internal class MusicRecorder {
    private var current: MusicPlay? = null
    val playingSong: Song? get() = current?.song
    private var lastSample = 0L
    private var saved = 0L
    private var lastRaw: Song? = null
    private var lastDuration = 0L
    private var lyricMode = false

    fun sample(address: String?, metadata: Song?, now: Long, duration: Long = 0, albumArtist: String = ""): MusicPlay? {
        val raw = metadata?.takeUnless { isPotPlayer(it.player) }
        var old = current
        val gap = now - lastSample !in 0L..3500L
        val previous = lastRaw
        val sameMetadata = !gap && address == old?.address && raw != null && previous != null &&
            raw.player == previous.player && raw.album == previous.album && raw.artist == previous.artist &&
            duration == lastDuration
        if (!sameMetadata) lyricMode = false
        val parsed = raw?.qqTrack(albumArtist)
        if (parsed != null && (parsed.artist == albumArtist ||
                (sameMetadata && previous?.title != raw.title))) {
            lyricMode = true
            if (sameMetadata) {
                // Re-label the first line too, keeping its original start time and ID.
                old = old?.copy(song = parsed)
                current = old
            }
        }
        lastRaw = raw
        lastDuration = duration
        val song = if (lyricMode) parsed ?: raw else raw
        val end = if (gap) lastSample else now
        lastSample = now
        if (gap || old?.song != song || old?.address != address) {
            current = if (address != null && song != null) {
                MusicPlay("phone_" + UUID.randomUUID(), address, "PHONE", now, now, song)
            } else null
            saved = now
        } else if (now - saved >= 5000) {
            saved = now
        } else return null
        return old?.takeIf { end > it.startMs }?.copy(endMs = end)
    }
}

internal suspend fun MusicDao.publishMusic(address: String, send: (JSONObject) -> Boolean) {
    val sent = mutableMapOf<String, MusicPlay>()
    phonePlays(address).collect { rows ->
        val changed = rows.filter { sent[it.id] != it && !isPotPlayer(it.song.player) }
        for (batch in changed.chunked(4)) {
            val payload = JSONArray()
            for (play in batch) {
                payload.put(JSONObject().put("id", play.id).put("start", play.startMs).put("end", play.endMs)
                    .put("title", play.song.title).put("artist", play.song.artist)
                    .put("album", play.song.album).put("player", play.song.player))
            }
            if (!send(JSONObject().put("op", "music5").put("address", address).put("rows", payload))) return@collect
            for (play in batch) sent[play.id] = play
        }
    }
}

internal fun pcMusic(row: JSONObject, address: String): MusicPlay? {
    val id = row.optString("id")
    val start = row.optLong("start")
    val end = row.optLong("end")
    if (!id.matches(Regex("pc_[0-9a-f]{32}")) || start <= 0 || end <= start ||
        end > System.currentTimeMillis() + 60000) return null
    val song = Song(row.optString("title").trim().take(120), row.optString("artist").take(100),
        row.optString("album").take(100), row.optString("player").trim().take(64))
    if (song.title.isEmpty() || song.player.isEmpty() || isPotPlayer(song.player)) return null
    return MusicPlay(id, address, "PC", start, end, song)
}

// Gaps caused by announcements belong to the same display row, never to played time.
private const val RECENT_GAP_MS = 30_000L

data class RecentPlay(
    val address: String,
    val source: String,
    val song: Song,
    val startMs: Long,
    val endMs: Long,
    val playedMs: Long
)

data class MusicReport(
    val count: Int,
    val totalMs: Long,
    val sources: List<Pair<String, Long>>,
    val songs: List<Pair<Song, Long>>,
    val artists: List<Pair<String, Long>>,
    val recent: List<RecentPlay>
) {
    fun summary(): String = buildString {
        appendLine("$count 首 · " + usageTime(totalMs))
        for ((source, time) in sources) appendLine("$source · " + usageTime(time))
        for ((song, time) in songs) appendLine(song.label + "  " + usageTime(time))
        if (artists.isNotEmpty()) append("常听歌手  " + artists.joinToString("、") { it.first })
    }.trim()
}

val Song.label: String get() = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" · ")

// Newest interval wins when the phone and computer overlap during handoff.
fun musicReport(plays: List<MusicPlay>, start: Long, now: Long): MusicReport {
    val sources = mutableMapOf<String, Long>()
    val songs = mutableMapOf<Pair<String, String>, Long>()
    val labels = mutableMapOf<Pair<String, String>, Song>()
    val artists = mutableMapOf<String, Long>()
    val recent = mutableListOf<RecentPlay>()
    var limit = now
    for (play in plays.sortedWith(compareByDescending<MusicPlay> { it.startMs }.thenByDescending { it.id })) {
        if (isPotPlayer(play.song.player)) continue
        val begin = maxOf(start, play.startMs)
        val end = minOf(limit, play.endMs)
        if (begin >= end) continue
        val time = end - begin
        val song = play.song
        val key = song.title.lowercase() to song.artist.lowercase()
        labels.putIfAbsent(key, song)
        songs[key] = (songs[key] ?: 0L) + time
        val source = (if (play.source == "PC") "电脑" else "手机") + " · " + song.player
        sources[source] = (sources[source] ?: 0L) + time
        if (song.artist.isNotBlank()) artists[song.artist] = (artists[song.artist] ?: 0L) + time
        val next = recent.lastOrNull()
        // After filling ten rows, never merge across a track outside the visible list.
        if (next != null && next.startMs == limit && limit - end <= RECENT_GAP_MS &&
            next.address == play.address && next.source == play.source &&
            next.song.player == song.player && next.song.album == song.album &&
            next.song.title.equals(song.title, ignoreCase = true) &&
            next.song.artist.equals(song.artist, ignoreCase = true)) {
            recent[recent.lastIndex] = next.copy(startMs = begin, playedMs = next.playedMs + time)
        } else if (recent.size < 10) {
            recent.add(RecentPlay(play.address, play.source, song, begin, end, time))
        }
        limit = begin
    }
    return MusicReport(songs.size, songs.values.sum(), sources.toList().sortedByDescending { it.second },
        songs.toList().sortedByDescending { it.second }.take(5).map { labels.getValue(it.first) to it.second },
        artists.toList().sortedByDescending { it.second }.take(3), recent)
}
