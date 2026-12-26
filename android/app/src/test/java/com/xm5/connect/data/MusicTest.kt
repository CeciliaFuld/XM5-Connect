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

    @Test fun greyNoteDoesNotMaskLaterArtwork() {
        assertTrue(isMusicPlaceholder(200, 200) { x, y ->
            val disc = x in 54..146 && y in 60..146
            val cutout = x in 81..119 && y !in 85..110
            if (disc && !cutout) 0xff5c5c5c.toInt() else 0xff323232.toInt()
        })
        assertFalse(isMusicPlaceholder(200, 200) { _, _ -> 0xff333333.toInt() })
        assertFalse(isMusicPlaceholder(200, 200) { _, _ -> 0xff3355aa.toInt() })
    }

    @Test fun potPlayerIsIgnoredBeforeOverlapAndNeverHidesAnUnrelatedSong() {
        for (player in listOf("PotPlayerMini64", "Daum PotPlayer", "com.kakao.potplayer",
            "PotPlayer (64 bit)", "C:\\Video\\PotPlayerMini.EXE")) assertTrue(isPotPlayer(player))
        assertFalse(isPotPlayer("NotPotPlayer"))
        assertFalse(isPotPlayer("PotPlayerRadio"))
        val music = MusicPlay("a", "xm5", "PC", 1000, 9000, song.copy(title = "PotPlayer"))
        val video = music.copy(id = "b", startMs = 2000, song = Song("Video", "Actor", "", "PotPlayerMini64"))
        val report = musicReport(listOf(music, video), 0, 10000)
        assertEquals(8000L, report.totalMs)
        assertEquals(music.song, report.recent.single().song)
        assertFalse(report.summary().contains("Video"))
        val recorder = MusicRecorder()
        recorder.sample("xm5", music.song, 1000)
        assertEquals(2000L, recorder.sample("xm5", video.song, 2000)!!.endMs)
        assertNull(recorder.playingSong)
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

    @Test fun recentGroupsAnnouncementsWithoutChargingGapsOrChangingCheckpoints() {
        val first = MusicPlay("a", "xm5", "PC", 1_000, 48_000, song)
        val middle = first.copy(id = "b", startMs = 51_000, endMs = 166_000)
        val last = first.copy(id = "c", startMs = 168_000, endMs = 195_000)
        val report = musicReport(listOf(first, last, middle), 0, 200_000)
        val play = report.recent.single()
        assertEquals(1_000L, play.startMs)
        assertEquals(195_000L, play.endMs)
        assertEquals(189_000L, play.playedMs)
        assertEquals(play.playedMs, report.totalMs)
        assertEquals(48_000L, first.endMs)
    }

    @Test fun recentSeparatesLongGapsOtherPlayersEditionsAndInterveningSongs() {
        val first = MusicPlay("a", "xm5", "PC", 1_000, 2_000, song)
        val second = first.copy(id = "b", startMs = 3_000, endMs = 4_000)
        val other = second.copy(song = song.copy(title = "B"))
        for (play in listOf(
            second.copy(startMs = 32_001, endMs = 33_000),
            second.copy(song = song.copy(player = "Spotify")),
            second.copy(song = song.copy(album = "Live")),
            second.copy(source = "PHONE")
        )) assertEquals(2, musicReport(listOf(first, play), 0, 40_000).recent.size)
        val more = List(10) { i ->
            first.copy(id = "n$i", song = song.copy(title = if (i == 0) "A" else "A$i"),
                startMs = 5_000L + 1_000L * i, endMs = 6_000L + 1_000L * i)
        }
        val report = musicReport(listOf(first, other) + more, 0, 40_000)
        assertEquals(10, report.recent.size)
        assertEquals(1_000L, report.recent.last().playedMs)
        assertEquals(12_000L, report.totalMs)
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
