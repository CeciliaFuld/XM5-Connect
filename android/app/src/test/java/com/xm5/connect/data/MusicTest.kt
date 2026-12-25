package com.xm5.connect.data

import org.junit.Assert.*
import org.junit.Test

class MusicTest {
    private val song = Song("A", "歌手", "专辑", "QQ 音乐")

    @Test fun artworkMatchesTheDesktopAndKeepsEditionsSeparate() {
        assertEquals("4cf21e211e5da1e03eb6fbbdf431f8aea9f6db0e6c221c4f14f1a574c5b4942b", AlbumArt.key(song))
        assertEquals(AlbumArt.key(song), AlbumArt.key(song.copy(title = " a ", player = "Spotify")))
        assertNotEquals(AlbumArt.key(song), AlbumArt.key(song.copy(album = "现场")))
    }

    @Test fun checkpointsSplitTracksAndNeverChargeSleepOrPause() {
        val recorder = MusicRecorder()
        for (i in 1L..5L) assertNull(recorder.sample("xm5", song, i * 1000))
        val first = recorder.sample("xm5", song, 6000)!!
        val changed = recorder.sample("xm5", song.copy(title = "B"), 7000)!!
        assertEquals(first.id, changed.id)
        assertEquals(6000L, changed.endMs - changed.startMs)
        assertNull(recorder.sample("xm5", song.copy(title = "B"), 8000))
        val lost = recorder.sample(null, null, 70000)!!
        assertEquals("B", lost.song.title)
        assertEquals(1000L, lost.endMs - lost.startMs)
        assertNull(recorder.sample(null, null, 80000))
    }

    @Test fun qqBluetoothLyricLinesStayOneSongAndPreserveStart() {
        val recorder = MusicRecorder()
        val raw = song.copy(artist = "歌名-歌手")
        for (i in 1L..8L) {
            val line = raw.copy(title = "第${i / 3}句")
            val row = recorder.sample("xm5", line, i * 1000, 90000)
            if (row != null) assertEquals("歌名", row.song.title)
        }
        val result = recorder.sample(null, null, 9000)!!
        assertEquals("歌名", result.song.title)
        assertEquals("歌手", result.song.artist)
        assertEquals(8000L, result.endMs - result.startMs)
    }

    @Test fun hyphenatedArtistCanChangeTracksNormally() {
        val recorder = MusicRecorder()
        val normal = song.copy(artist = "A-B")
        recorder.sample("xm5", normal, 1000, 91000)
        assertEquals(normal, recorder.sample("xm5", normal.copy(title = "B"), 2000, 92000)!!.song)
    }

    @Test fun overlapAndDateBoundaryCountOneCopyAcrossDevices() {
        val a = MusicPlay("a", "xm5", "PC", 1000, 6000, song)
        val b = a.copy(id = "b", source = "PHONE", startMs = 5000, endMs = 9000)
        val report = musicReport(listOf(a, b), 2000, 8000)
        assertEquals(1, report.count)
        assertEquals(6000L, report.totalMs)
        assertEquals(listOf(3000L, 3000L), report.sources.map { it.second })
        assertEquals(6000L, report.artists.single().second)
        assertEquals(2, report.recent.size)
    }
}
