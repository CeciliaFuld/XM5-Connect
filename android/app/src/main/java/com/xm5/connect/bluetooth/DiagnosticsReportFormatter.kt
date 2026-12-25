package com.xm5.connect.bluetooth

import com.xm5.connect.model.ConnectionState
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.model.ProtocolLogEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun formatDiagnosticsReport(
    state: HeadphoneState,
    capabilityFrames: List<String>,
    logs: List<ProtocolLogEntry>
): String {
    val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    val nowStr = formatter.format(Date())
    val connText = when (val c = state.connectionState) {
        is ConnectionState.CONNECTED -> "CONNECTED"
        is ConnectionState.CONNECTING -> "CONNECTING"
        is ConnectionState.SCANNING -> "SCANNING"
        is ConnectionState.DISCONNECTED -> "DISCONNECTED"
        is ConnectionState.ERROR -> "ERROR(${c.message})"
    }

    return buildString {
        appendLine("=== XM5 Connect Protocol Diagnostics Report ===")
        appendLine("App Version      : ${com.xm5.connect.BuildConfig.VERSION_NAME} (Sony MDR V2)")
        appendLine("Generated At     : $nowStr")
        appendLine("Operation Mode   : ${state.operationMode}")
        appendLine("Connection State : $connText")
        appendLine("Phone codec      : ${state.phoneCodec} (previously ${state.lastPhoneCodec})")
        appendLine("Device / FW      : ${state.deviceName} / ${state.firmwareVersion}")
        appendLine("Battery / Codec  : ${state.batteryLevel}% (charging=${state.isCharging}) / ${state.codec}")
        appendLine("Ambient Control  : mode=${state.ambientSoundMode}, level=${state.ambientSoundLevel}, focusOnVoice=${state.focusOnVoice}")
        appendLine("Equalizer / DSEE : preset=${state.eqPreset}, bands=${state.eqBands}, clearBass=${state.clearBass}, dsee=${state.dseeExtreme}")
        appendLine("Connection Qual  : ${state.connectionQualityMode}, multipoint=${state.multipointEnabled}")
        appendLine("Quick Access     : slots=(double=${state.quickAccessDoublePress}, triple=${state.quickAccessTriplePress}), actions=(double=${state.quickAccessDoubleAction}, triple=${state.quickAccessTripleAction})")
        state.lastQuickAccessTriggerEvent?.let {
            appendLine("Last QA Trigger  : $it")
        }
        appendLine()
        appendLine("--- Captured Capability Frames (${capabilityFrames.size}) ---")
        if (capabilityFrames.isEmpty()) {
            appendLine("(none captured yet)")
        } else {
            capabilityFrames.forEach { appendLine(it) }
        }
        appendLine()
        val tail = logs.takeLast(50)
        appendLine("--- Recent Protocol Frames (last ${tail.size} of ${logs.size}) ---")
        if (tail.isEmpty()) {
            appendLine("(no frames recorded)")
        } else {
            for (entry in tail) {
                val ts = formatter.format(Date(entry.timestampMs))
                val blockedTag = if (entry.blockedByWhitelist) " [BLOCKED]" else ""
                val hexPart = if (entry.rawHex.isNotBlank()) " | ${entry.rawHex}" else ""
                appendLine("[$ts] ${entry.direction}$blockedTag ${entry.frameType} ${entry.commandName}: ${entry.summary}$hexPart")
            }
        }
    }
}
