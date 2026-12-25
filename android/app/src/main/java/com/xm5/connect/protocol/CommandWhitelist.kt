package com.xm5.connect.protocol

/**
 * Strict outbound safety allowlist for Sony WH-1000XM5 MDR V2 commands.
 *
 * Prevents destructive or unverified commands from ever reaching the Bluetooth RFCOMM
 * socket—most critically OTA firmware update commands (`UPDT_*`, 0x30..0x3F),
 * factory reset (`0xF8 0x09 ...`), reboot (`0x98 0x00 0x16 ...`), V1 opcode
 * collisions, and unknown write payloads.
 *
 * Because Sony reuses command opcodes across sub-types (e.g. `0xF8` handles both
 * safe system settings AND factory reset `0xF8 0x09`), validation inspects the full
 * payload pattern and parameter bounds rather than only the first byte.
 */
object CommandWhitelist {

    sealed interface WhitelistResult {
        data class Allowed(val commandName: String) : WhitelistResult
        data class Blocked(val commandName: String, val reason: String) : WhitelistResult
    }

    private val VALID_EQ_PRESET_CODES: Set<Int> = setOf(
        0x00, // OFF
        0x10, 0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, // Built-in presets
        0xA0, 0xA1, 0xA2 // MANUAL, CUSTOM_1, CUSTOM_2
    )

    private val VALID_CUSTOM_EQ_SLOTS: Set<Int> = setOf(0xA0, 0xA1, 0xA2)

    private val VALID_VOICE_ASSISTANT_CODES: Set<Int> = setOf(
        0x30, // System default / mobile device
        0x31, // Google Assistant
        0x32, // Amazon Alexa
        0xFF  // Off
    )

    private val VALID_QUICK_ACCESS_CODES: Set<Int> = setOf(
        0x00, // None
        0x01, // Spotify Tap
        0x02  // Endel
    )

    /**
     * Validates an outbound Table 1 (`0x0C`) command payload.
     */
    fun validateOutbound(payload: ByteArray): WhitelistResult =
        validateOutbound(V2FrameCodec.DATA_TYPE_MDR_T1, payload)

    /**
     * Validates an outbound Sony V2 frame given its [dataType] and unescaped [payload].
     */
    fun validateOutbound(dataType: Byte, payload: ByteArray): WhitelistResult {
        if (dataType == V2FrameCodec.DATA_TYPE_ACK) {
            return if (payload.isEmpty()) {
                WhitelistResult.Allowed("ACK")
            } else {
                WhitelistResult.Blocked("ACK", "ACK frame must carry an empty payload")
            }
        }

        if (payload.isEmpty()) {
            return WhitelistResult.Blocked("EMPTY", "Data frame cannot have an empty payload")
        }

        return when (dataType) {
            V2FrameCodec.DATA_TYPE_MDR_T1 -> validateTable1(payload)
            V2FrameCodec.DATA_TYPE_MDR_T2 -> validateTable2(payload)
            else -> WhitelistResult.Blocked(
                "UNKNOWN_TYPE_0x${dataType.toHexByte()}",
                "Unsupported V2 frame dataType 0x${dataType.toHexByte()}"
            )
        }
    }

    private fun validateTable1(p: ByteArray): WhitelistResult {
        val cmd = p[0].toInt() and 0xFF
        val sub = if (p.size > 1) p[1].toInt() and 0xFF else -1

        // 1. Explicit hard-block rules for dangerous commands
        if (cmd in 0x30..0x3F) {
            return WhitelistResult.Blocked(
                "UPDT_0x${p[0].toHexByte()}",
                "OTA / firmware update commands (0x30..0x3F) are strictly prohibited"
            )
        }
        if (cmd == 0xF8 && sub == 0x09) {
            return WhitelistResult.Blocked(
                "FACTORY_RESET_SET",
                "Factory reset command (0xF8 0x09) is strictly prohibited"
            )
        }
        if (cmd == 0x98 && p.size >= 3 && (p[1].toInt() and 0xFF) == 0x00 && (p[2].toInt() and 0xFF) == 0x16) {
            return WhitelistResult.Blocked(
                "SYSTEM_CONTROL_REBOOT",
                "Remote reboot command (0x98 0x00 0x16) is strictly prohibited"
            )
        }
        if (cmd == 0x84) {
            return WhitelistResult.Blocked(
                "NC_OPTIMIZER_START",
                "Legacy V1 NC optimizer command (0x84) is blocked on V2 devices"
            )
        }

        // 2. Strict allowlist of safe WH-1000XM5 V2 Table 1 commands
        return when (cmd) {
            // Init / identity / capabilities (read-only)
            0x00 -> if (p.size == 2 && sub == 0x00) {
                WhitelistResult.Allowed("CONNECT_GET_PROTOCOL_INFO")
            } else {
                blocked("CONNECT_0x00", "Only 00 00 protocol info request is allowed")
            }

            0x02 -> if (p.size == 2 && sub == 0x00) {
                WhitelistResult.Allowed("CONNECT_GET_CAPABILITY_INFO")
            } else {
                blocked("CONNECT_0x02", "Only 02 00 device capability info request is allowed")
            }

            0x04 -> if (p.size == 2 && sub in setOf(0x01, 0x02, 0x03)) {
                WhitelistResult.Allowed("CONNECT_GET_DEVICE_INFO")
            } else {
                blocked("CONNECT_0x04", "Unsupported device info inquiry subtype")
            }

            0x06 -> if (p.size == 2 && sub == 0x00) {
                WhitelistResult.Allowed("CONNECT_GET_SUPPORT_FUNCTION_T1")
            } else {
                blocked("CONNECT_0x06", "Only 06 00 support function inquiry is allowed")
            }

            // Audio codec inquiry (read-only)
            0x12 -> if (p.size == 2 && sub == 0x02) {
                WhitelistResult.Allowed("COMMON_GET_AUDIO_CODEC")
            } else {
                blocked("COMMON_0x12", "Only 12 02 audio codec inquiry is allowed")
            }

            // Battery inquiry (read-only; note: V2 0x22 is battery GET, never sent to V1 devices)
            0x22 -> if (p.size == 2 && (sub == 0x00 || sub == 0x08)) {
                WhitelistResult.Allowed("POWER_GET_BATTERY")
            } else {
                blocked("POWER_0x22", "Only V2 battery inquiry (22 00 / 22 08) is allowed")
            }

            // User-initiated remote power off (explicitly allowed by spec)
            0x24 -> if (p.size == 3 && sub == 0x03 && (p[2].toInt() and 0xFF) == 0x01) {
                WhitelistResult.Allowed("POWER_SET_OFF")
            } else {
                blocked("POWER_0x24", "Only explicit user power-off (24 03 01) is allowed")
            }

            // Auto power off GET / SET
            0x26 -> if (p.size == 2 && sub == 0x05) {
                WhitelistResult.Allowed("POWER_GET_AUTO_POWER_OFF")
            } else {
                blocked("POWER_0x26", "Unsupported auto power off GET subtype")
            }

            0x28 -> if (p.size == 4 && sub == 0x05 &&
                p[2].toInt() in 0x10..0x11 && p[3].toInt() == 0
            ) {
                WhitelistResult.Allowed("POWER_SET_AUTO_POWER_OFF")
            } else {
                blocked("POWER_0x28", "Invalid auto power off SET payload or value")
            }

            // Equalizer GET / SET
            0x50 -> if (p.size == 3 && sub == 0x00 && (p[2].toInt() and 0xFF) == 0x01) {
                WhitelistResult.Allowed("EQEBB_GET_CAPABILITY")
            } else {
                blocked("EQEBB_0x50", "Unsupported EQ capability inquiry")
            }

            0x52 -> if (p.size == 2 && sub == 0x00) {
                WhitelistResult.Allowed("EQEBB_GET_STATUS")
            } else {
                blocked("EQEBB_0x52", "Unsupported EQ status inquiry")
            }

            0x56 -> if (p.size == 2 && sub == 0x00) {
                WhitelistResult.Allowed("EQEBB_GET_PARAM")
            } else {
                blocked("EQEBB_0x56", "Only V2 EQ inquiry (56 00) is allowed")
            }

            0x58 -> validateEqSet(p)

            // Ambient Sound Control & NC/AMB button cycle GET / SET
            0x66 -> if (p.size == 2 && sub in setOf(0x15, 0x17, 0x30)) {
                WhitelistResult.Allowed(if (sub == 0x30) "NCASM_GET_BUTTON_CYCLE" else "NCASM_GET_PARAM")
            } else {
                blocked("NCASM_0x66", "Unsupported NC/ASM GET subtype")
            }

            0x68 -> validateNcAsmSet(p)

            // Fixed message alert enable & Multipoint confirmation response
            0x94 -> if (p.size == 3 && sub == 0x00 && (p[2].toInt() and 0xFF) == 0x00) {
                WhitelistResult.Allowed("ALERT_ENABLE_FIXED_MESSAGE")
            } else {
                blocked("ALERT_0x94", "Only fixed-message alert subscription (94 00 00) is allowed")
            }

            0x98 -> if (p.size == 4 && sub == 0x00 &&
                (p[2].toInt() and 0xFF) in setOf(0x06, 0x07, 0x70) &&
                (p[3].toInt() and 0xFF) in 0x00..0x01
            ) {
                WhitelistResult.Allowed("ALERT_SET_MULTIPOINT_CONFIRM")
            } else {
                blocked("SYSTEM_CONTROL_0x98", "Blocked non-whitelisted system control write (0x98)")
            }

            // Playback volume read-only query
            0xA6 -> if (p.size == 2 && sub == 0x20) {
                WhitelistResult.Allowed("PLAYBACK_GET_VOLUME")
            } else {
                blocked("PLAYBACK_0xA6", "Unsupported playback GET subtype")
            }

            // General Settings (Touch Panel slot D1, Multipoint slot D2, etc.)
            0xD0 -> if (p.size == 3 && sub in 0xD1..0xD4 && (p[2].toInt() and 0xFF) == 0x01) {
                WhitelistResult.Allowed("GS_GET_CAPABILITY")
            } else {
                blocked("GS_0xD0", "Unsupported general setting capability inquiry")
            }

            0xD6 -> if (p.size == 2 && sub in 0xD1..0xD4) {
                WhitelistResult.Allowed("GS_GET_PARAM")
            } else {
                blocked("GS_0xD6", "Unsupported general setting GET slot")
            }

            0xD8 -> if (p.size == 4 && sub in 0xD1..0xD4 &&
                (p[2].toInt() and 0xFF) == 0x00 &&
                (p[3].toInt() and 0xFF) in 0x00..0x01
            ) {
                WhitelistResult.Allowed("GS_SET_PARAM_BOOLEAN")
            } else {
                blocked("GS_0xD8", "Invalid general setting boolean SET payload")
            }

            // Audio: Connection Quality (0x00 / 0x02) & DSEE Extreme (0x01)
            0xE0 -> if (p.size == 2 && sub == 0x01) {
                WhitelistResult.Allowed("AUDIO_GET_DSEE_CAPABILITY")
            } else {
                blocked("AUDIO_0xE0", "Unsupported audio capability inquiry")
            }

            0xE2 -> if (p.size == 2 && sub == 0x01) {
                WhitelistResult.Allowed("AUDIO_GET_DSEE_STATUS")
            } else {
                blocked("AUDIO_0xE2", "Unsupported audio status inquiry")
            }

            0xE6 -> if (p.size == 2 && sub in setOf(0x00, 0x01, 0x02)) {
                WhitelistResult.Allowed(if (sub == 0x01) "AUDIO_GET_DSEE" else "AUDIO_GET_CONNECTION_QUALITY")
            } else {
                blocked("AUDIO_0xE6", "Unsupported audio parameter GET subtype")
            }

            0xE8 -> if (p.size == 3 && sub in setOf(0x00, 0x01, 0x02) && (p[2].toInt() and 0xFF) in 0x00..0x01) {
                WhitelistResult.Allowed(if (sub == 0x01) "AUDIO_SET_DSEE" else "AUDIO_SET_CONNECTION_QUALITY")
            } else {
                blocked("AUDIO_0xE8", "Invalid audio parameter SET payload")
            }

            // System settings GET / SET (Pause when removed, Voice Assistant, Speak-to-Chat, Quick Access)
            0xF0 -> if (p.size == 2 && sub in setOf(0x03, 0x0D)) {
                WhitelistResult.Allowed("SYSTEM_GET_CAPABILITY")
            } else {
                blocked("SYSTEM_0xF0", "Unsupported system capability GET")
            }

            0xF6 -> if (p.size == 2 && sub in setOf(0x01, 0x03, 0x04, 0x0C, 0x0D)) {
                WhitelistResult.Allowed("SYSTEM_GET_PARAM")
            } else {
                blocked("SYSTEM_0xF6", "Unsupported system parameter GET subtype")
            }

            0xF8 -> validateSystemSet(p)

            0xFA -> if (p.size == 2 && sub in setOf(0x03, 0x0C)) {
                WhitelistResult.Allowed("SYSTEM_GET_EXT_PARAM")
            } else {
                blocked("SYSTEM_0xFA", "Unsupported extended system GET subtype")
            }

            0xFC -> validateSystemExtSet(p)

            else -> blocked(
                "UNKNOWN_T1_0x${p[0].toHexByte()}",
                "Command 0x${p[0].toHexByte()} is not on the WH-1000XM5 V2 safety allowlist"
            )
        }
    }

    private fun validateEqSet(p: ByteArray): WhitelistResult {
        if (p.size < 4 || (p[1].toInt() and 0xFF) != 0x00) {
            return blocked("EQEBB_SET", "Invalid V2 EQ SET header")
        }
        val preset = p[2].toInt() and 0xFF
        val count = p[3].toInt() and 0xFF
        return when {
            count == 0 && p.size == 4 && preset in VALID_EQ_PRESET_CODES ->
                WhitelistResult.Allowed("EQEBB_SET_PRESET")
            count == 6 && p.size == 10 && preset in VALID_CUSTOM_EQ_SLOTS &&
                (4..9).all { (p[it].toInt() and 0xFF) in 0..20 } ->
                WhitelistResult.Allowed("EQEBB_SET_CUSTOM_BANDS")
            else ->
                blocked("EQEBB_SET", "EQ preset/band count/range out of safe WH-1000XM5 bounds")
        }
    }

    private fun validateNcAsmSet(p: ByteArray): WhitelistResult {
        if (p.size < 2) return blocked("NCASM_SET", "Truncated NC/ASM SET payload")
        val sub = p[1].toInt() and 0xFF
        return when (sub) {
            0x15, 0x17 -> {
                if (p.size != 7) {
                    return blocked("NCASM_SET", "V2 NC/ASM SET must be 7 bytes")
                }
                val changeStatus = p[2].toInt() and 0xFF
                val totalEffect = p[3].toInt() and 0xFF
                val mode = p[4].toInt() and 0xFF
                val focusVoice = p[5].toInt() and 0xFF
                val level = p[6].toInt() and 0xFF
                if (changeStatus in 0..1 && totalEffect in 0..1 && mode in 0..1 &&
                    focusVoice in 0..1 && level in 1..20
                ) {
                    WhitelistResult.Allowed("NCASM_SET_PARAM")
                } else {
                    blocked("NCASM_SET", "NC/ASM parameters out of valid WH-1000XM5 range (level must be 1..20)")
                }
            }
            0x30 -> {
                if (p.size == 3 && (p[2].toInt() and 0xFF) in 0x01..0x04) {
                    WhitelistResult.Allowed("NCASM_SET_BUTTON_CYCLE")
                } else {
                    blocked("NCASM_SET_BUTTON_CYCLE", "Invalid NC/AMB button cycle code")
                }
            }
            else -> blocked("NCASM_SET", "Unsupported NC/ASM SET subtype 0x${p[1].toHexByte()}")
        }
    }

    private fun validateSystemSet(p: ByteArray): WhitelistResult {
        if (p.size < 3) return blocked("SYSTEM_SET", "Truncated 0xF8 system SET payload")
        val sub = p[1].toInt() and 0xFF
        return when (sub) {
            // Pause when taken off: F8 01 <00=on | 01=off>
            0x01 -> if (p.size == 3 && (p[2].toInt() and 0xFF) in 0..1) {
                WhitelistResult.Allowed("SYSTEM_SET_PAUSE_WHEN_REMOVED")
            } else {
                blocked("SYSTEM_SET_PAUSE_WHEN_REMOVED", "Invalid pause-when-removed payload")
            }
            // Voice Assistant: F8 04 <30|31|32|FF>
            0x04 -> if (p.size == 3 && (p[2].toInt() and 0xFF) in VALID_VOICE_ASSISTANT_CODES) {
                WhitelistResult.Allowed("SYSTEM_SET_VOICE_ASSISTANT")
            } else {
                blocked("SYSTEM_SET_VOICE_ASSISTANT", "Invalid voice assistant mode code")
            }
            // Speak-to-Chat enabled: F8 0C <00=on | 01=off> 01
            0x0C -> if (p.size == 4 && (p[2].toInt() and 0xFF) in 0..1 && (p[3].toInt() and 0xFF) == 0x01) {
                WhitelistResult.Allowed("SYSTEM_SET_SPEAK_TO_CHAT_ENABLED")
            } else {
                blocked("SYSTEM_SET_SPEAK_TO_CHAT_ENABLED", "Invalid Speak-to-Chat enabled payload")
            }
            // Quick Access slots: F8 0D 02 <double> <triple>
            0x0D -> if (p.size == 5 && (p[2].toInt() and 0xFF) == 0x02 &&
                (p[3].toInt() and 0xFF) in VALID_QUICK_ACCESS_CODES &&
                (p[4].toInt() and 0xFF) in VALID_QUICK_ACCESS_CODES
            ) {
                WhitelistResult.Allowed("SYSTEM_SET_QUICK_ACCESS")
            } else {
                blocked("SYSTEM_SET_QUICK_ACCESS", "Invalid Quick Access slot codes")
            }
            else -> blocked("SYSTEM_SET_0xF8", "Blocked non-whitelisted 0xF8 subtype 0x${p[1].toHexByte()}")
        }
    }

    private fun validateSystemExtSet(p: ByteArray): WhitelistResult {
        if (p.size < 2) return blocked("SYSTEM_EXT_SET", "Truncated 0xFC payload")
        val sub = p[1].toInt() and 0xFF
        return when (sub) {
            // Speak-to-Chat sensitivity & timeout: FC 0C <00..02> <00..03>
            0x0C -> if (p.size == 4 &&
                (p[2].toInt() and 0xFF) in 0..2 &&
                (p[3].toInt() and 0xFF) in 0..3
            ) {
                WhitelistResult.Allowed("SYSTEM_SET_SPEAK_TO_CHAT_CONFIG")
            } else {
                blocked("SYSTEM_SET_SPEAK_TO_CHAT_CONFIG", "Invalid Speak-to-Chat sensitivity/duration")
            }
            // NC/AMB button mode: FC 03 01 <00|35> 01 00 <01..04>
            0x03 -> if (p.size == 7 &&
                (p[2].toInt() and 0xFF) == 0x01 &&
                (p[3].toInt() and 0xFF) in setOf(0x00, 0x35) &&
                (p[4].toInt() and 0xFF) == 0x01 &&
                (p[5].toInt() and 0xFF) == 0x00 &&
                (p[6].toInt() and 0xFF) in 0x01..0x04
            ) {
                WhitelistResult.Allowed("SYSTEM_SET_NC_AMB_BUTTON_MODE")
            } else {
                blocked("SYSTEM_SET_NC_AMB_BUTTON_MODE", "Invalid NC/AMB button mode payload")
            }
            else -> blocked("SYSTEM_EXT_SET_0xFC", "Blocked non-whitelisted 0xFC subtype 0x${p[1].toHexByte()}")
        }
    }

    private fun validateTable2(p: ByteArray): WhitelistResult {
        val cmd = p[0].toInt() and 0xFF
        val sub = if (p.size > 1) p[1].toInt() and 0xFF else -1

        // Explicit block for destructive unpair / pairing reset operations on Table 2
        if (cmd == 0x3C && p.size >= 3 && (sub == 0x00 || sub == 0x02) && (p[2].toInt() and 0xFF) == 0x02) {
            return WhitelistResult.Blocked(
                "T2_PERI_UNPAIR",
                "Unpairing devices over Table 2 (0x3C .. 0x02) is blocked"
            )
        }

        return when (cmd) {
            // T2 support function list
            0x06 -> if (p.size == 2 && sub == 0x00) {
                WhitelistResult.Allowed("T2_GET_SUPPORT_FUNCTION")
            } else {
                blocked("T2_0x06", "Only T2 06 00 support function inquiry is allowed")
            }

            // Multipoint paired/connected device list & auto-source-switch GET
            0x36 -> if (p.size == 2 && sub in setOf(0x00, 0x01, 0x02)) {
                WhitelistResult.Allowed("T2_PERI_GET_PARAM")
            } else {
                blocked("T2_0x36", "Unsupported T2 peripheral GET subtype")
            }

            // Multipoint auto source switch (playback lock) SET: 38 01 <00|01>
            0x38 -> if (p.size == 3 && sub == 0x01 && (p[2].toInt() and 0xFF) in 0..1) {
                WhitelistResult.Allowed("T2_PERI_SET_AUTO_SOURCE_SWITCH")
            } else {
                blocked("T2_0x38", "Only auto-source-switch toggle (38 01 00|01) is allowed")
            }

            // Multipoint switch active audio source: 3C 01 <17 ASCII MAC bytes>
            0x3C -> if (p.size == 19 && sub == 0x01 && isAsciiMac(p, 2)) {
                WhitelistResult.Allowed("T2_PERI_SOURCE_SWITCH")
            } else {
                blocked("T2_0x3C", "Only safe active-audio source switch (3C 01 <MAC>) is allowed")
            }

            // Voice Guidance GET / SET
            0x46 -> if (p.size == 2 && sub in setOf(0x01, 0x20)) {
                WhitelistResult.Allowed("T2_VOICE_GUIDANCE_GET")
            } else {
                blocked("T2_0x46", "Unsupported voice guidance GET subtype")
            }

            0x48 -> when (sub) {
                0x01 -> if (p.size == 3 && (p[2].toInt() and 0xFF) in 0..1) {
                    WhitelistResult.Allowed("T2_VOICE_GUIDANCE_SET_ENABLED")
                } else {
                    blocked("T2_VOICE_GUIDANCE_SET", "Invalid voice guidance toggle payload")
                }
                0x20 -> if (p.size == 4 && p[2].toInt() in -2..2 && (p[3].toInt() and 0xFF) == 0x00) {
                    WhitelistResult.Allowed("T2_VOICE_GUIDANCE_SET_VOLUME")
                } else {
                    blocked("T2_VOICE_GUIDANCE_SET_VOLUME", "Voice guidance volume must be in -2..+2")
                }
                else -> blocked("T2_0x48", "Unsupported voice guidance SET subtype")
            }

            else -> blocked(
                "UNKNOWN_T2_0x${p[0].toHexByte()}",
                "Table 2 command 0x${p[0].toHexByte()} is not on the safety allowlist"
            )
        }
    }

    private fun isAsciiMac(bytes: ByteArray, offset: Int): Boolean {
        if (offset + 17 > bytes.size) return false
        for (i in 0 until 17) {
            val c = bytes[offset + i].toInt() and 0xFF
            val valid = if (i % 3 == 2) {
                c == ':'.code
            } else {
                (c in '0'.code..'9'.code) || (c in 'A'.code..'F'.code) || (c in 'a'.code..'f'.code)
            }
            if (!valid) return false
        }
        return true
    }

    private fun blocked(name: String, reason: String): WhitelistResult.Blocked =
        WhitelistResult.Blocked(commandName = name, reason = reason)
}
