package com.xm5.connect.sync

import com.xm5.connect.bluetooth.DemoXm5Repository
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.ConnectionState
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanSyncProtocolTest {

    @Test
    fun stateUpdateRoundTripPreservesAllFieldsAndConnectedDevices() {
        val demo = DemoXm5Repository()
        val msg = LanSyncProtocol.buildStateUpdate(
            state = demo.state.value,
            controlHolder = ControlHolder.PHONE,
            timestampMs = 1734660000000L
        )
        val json = LanSyncProtocol.encode(msg)
        val decoded = LanSyncProtocol.decode(json)

        assertTrue(decoded is LanSyncProtocol.SyncMessage.StateUpdate)
        val parsed = decoded as LanSyncProtocol.SyncMessage.StateUpdate
        assertEquals("WH-1000XM5", parsed.deviceName)
        assertEquals("2.5.1", parsed.firmwareVersion)
        assertEquals(86, parsed.batteryLevel)
        assertEquals("LDAC", parsed.codec)
        assertEquals(ControlHolder.PHONE, parsed.controlHolder)
        assertEquals(2, parsed.connectedDevices.size)
        assertEquals("realme GT6", parsed.connectedDevices[0].name)
        assertTrue(parsed.connectedDevices[0].isPlayingAudio)
    }

    @Test
    fun allFiveMessageTypesEncodeAndDecodeCleanly() {
        val cmd = LanSyncProtocol.SyncMessage.Command(
            action = "set_ambient_sound",
            params = mapOf("mode" to "AMBIENT_SOUND", "level" to 15, "focusOnVoice" to true),
            timestampMs = 100L
        )
        val decodedCmd = LanSyncProtocol.decode(LanSyncProtocol.encode(cmd)) as LanSyncProtocol.SyncMessage.Command
        assertEquals("set_ambient_sound", decodedCmd.action)
        assertEquals("AMBIENT_SOUND", decodedCmd.params["mode"])
        assertEquals(15L, decodedCmd.params["level"])
        assertEquals(true, decodedCmd.params["focusOnVoice"])

        val notif = LanSyncProtocol.SyncMessage.Notification(
            app = "微信",
            sender = "张三",
            text = "你好 \"XM5\"!\n测试换行",
            speak = true,
            timestampMs = 200L
        )
        val decodedNotif = LanSyncProtocol.decode(LanSyncProtocol.encode(notif)) as LanSyncProtocol.SyncMessage.Notification
        assertEquals("微信", decodedNotif.app)
        assertEquals("张三", decodedNotif.sender)
        assertEquals("你好 \"XM5\"!\n测试换行", decodedNotif.text)
        assertTrue(decodedNotif.speak)

        val handoff = LanSyncProtocol.SyncMessage.ControlHandoff(
            target = ControlHolder.PC,
            action = "request",
            reason = "desktop_takeover",
            timestampMs = 300L
        )
        val decodedHandoff = LanSyncProtocol.decode(LanSyncProtocol.encode(handoff)) as LanSyncProtocol.SyncMessage.ControlHandoff
        assertEquals(ControlHolder.PC, decodedHandoff.target)
        assertEquals("request", decodedHandoff.action)
        assertEquals("desktop_takeover", decodedHandoff.reason)

        val sync = LanSyncProtocol.SyncMessage.SessionSync(
            device = ControlHolder.PC,
            sessionsJsonArray = "[{\"durationMinutes\":25,\"codec\":\"LDAC\"}]",
            timestampMs = 400L
        )
        val decodedSync = LanSyncProtocol.decode(LanSyncProtocol.encode(sync)) as LanSyncProtocol.SyncMessage.SessionSync
        assertEquals(ControlHolder.PC, decodedSync.device)
        assertTrue(decodedSync.sessionsJsonArray.contains("LDAC"))
    }

    @Test
    fun lanSyncServerExecutesPcCommandsAndArbitratesControlHandoff() {
        val demo = DemoXm5Repository()
        val server = LanSyncServer(context = null, repository = demo)

        // 1. Incoming PC command to set ambient sound
        val ambientJson = LanSyncProtocol.encode(
            LanSyncProtocol.SyncMessage.Command(
                action = "set_ambient_sound",
                params = mapOf("mode" to "AMBIENT_SOUND", "level" to 18, "focusOnVoice" to true)
            )
        )
        assertTrue(server.processIncomingMessage(ambientJson))
        assertEquals(AmbientSoundMode.AMBIENT_SOUND, demo.state.value.ambientSoundMode)
        assertEquals(18, demo.state.value.ambientSoundLevel)
        assertTrue(demo.state.value.focusOnVoice)

        // 2. Incoming PC command to set EQ, DSEE, Speak-to-Chat, Connection Quality
        assertTrue(
            server.processIncomingMessage(
                LanSyncProtocol.encode(
                    LanSyncProtocol.SyncMessage.Command("set_eq_preset", mapOf("preset" to "BASS_BOOST"))
                )
            )
        )
        assertEquals(EqPreset.BASS_BOOST, demo.state.value.eqPreset)

        assertTrue(
            server.processIncomingMessage(
                LanSyncProtocol.encode(
                    LanSyncProtocol.SyncMessage.Command("set_dsee", mapOf("enabled" to false))
                )
            )
        )
        assertFalse(demo.state.value.dseeExtreme)

        assertTrue(
            server.processIncomingMessage(
                LanSyncProtocol.encode(
                    LanSyncProtocol.SyncMessage.Command(
                        "set_speak_to_chat",
                        mapOf("enabled" to true, "sensitivity" to "HIGH", "duration" to "SHORT_5S")
                    )
                )
            )
        )
        assertTrue(demo.state.value.speakToChatEnabled)
        assertEquals(SpeakToChatSensitivity.HIGH, demo.state.value.speakToChatSensitivity)
        assertEquals(SpeakToChatDuration.SHORT_5S, demo.state.value.speakToChatDuration)

        assertTrue(
            server.processIncomingMessage(
                LanSyncProtocol.encode(
                    LanSyncProtocol.SyncMessage.Command(
                        "set_connection_quality",
                        mapOf("mode" to "STABLE_CONNECTION")
                    )
                )
            )
        )
        assertEquals(ConnectionQualityMode.STABLE_CONNECTION, demo.state.value.connectionQualityMode)

        // 3. Control handoff to PC disconnects phone RFCOMM & switches holder to PC
        val handoffToPc = LanSyncProtocol.encode(
            LanSyncProtocol.SyncMessage.ControlHandoff(target = ControlHolder.PC, action = "request")
        )
        assertTrue(server.processIncomingMessage(handoffToPc))
        assertEquals(ControlHolder.PC, server.syncState.value.controlHolder)
        assertEquals(ConnectionState.DISCONNECTED, demo.state.value.connectionState)

        // 4. Phone reclaims control -> reconnects & switches holder back to PHONE
        server.requestControlHandoff(ControlHolder.PHONE)
        assertEquals(ControlHolder.PHONE, server.syncState.value.controlHolder)
        assertEquals(ConnectionState.CONNECTED, demo.state.value.connectionState)

        // 5. Session sync callback receives PC sessions JSON
        var receivedSessions: String? = null
        server.setOnSessionSyncReceived { receivedSessions = it }
        val syncJson = LanSyncProtocol.encode(
            LanSyncProtocol.SyncMessage.SessionSync(ControlHolder.PC, "[{\"durationMinutes\":40}]")
        )
        assertTrue(server.processIncomingMessage(syncJson))
        assertTrue(receivedSessions?.contains("40") == true)
    }
}
