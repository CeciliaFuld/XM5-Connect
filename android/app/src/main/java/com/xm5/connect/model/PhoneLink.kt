package com.xm5.connect.model

/** Sony reports one source at a time. Android reports its own negotiated A2DP link. */
internal fun HeadphoneState.withPhoneLink(
    connected: Boolean,
    adapterName: String?,
    streaming: Boolean,
    negotiated: AudioCodec
): HeadphoneState {
    if (operationMode == OperationMode.DEMO) return this
    val sources = connectedDevices.filter { it.isConnected }
    val selected = sources.singleOrNull { it.isPlayingAudio }
    val local = adapterName?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
        sources.singleOrNull { it.name.trim().equals(name, ignoreCase = true) }
    }
    val sameSource = selected != null && selected == local
    val onlyPhone = sources.size == 1 && connected
    val verified = selected != null && selected.macAddress == codecSourceMac
    val link = when {
        !connected -> AudioCodec.UNKNOWN
        negotiated != AudioCodec.UNKNOWN -> negotiated
        onlyPhone && (selected == null || verified) -> codec
        sameSource && verified -> codec
        else -> AudioCodec.UNKNOWN
    }
    return copy(phoneConnected = connected, phoneStreaming = connected && streaming,
        phoneIsSource = connected && (sameSource || onlyPhone),
        phoneSourceMac = if (connected) local?.macAddress else null, phoneCodec = link)
}
