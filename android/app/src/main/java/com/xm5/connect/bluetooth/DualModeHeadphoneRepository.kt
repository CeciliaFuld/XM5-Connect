package com.xm5.connect.bluetooth

import android.content.Context
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AutoPowerOffMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.HeadphoneColorway
import com.xm5.connect.model.HeadphoneRepository
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.model.NcAmbButtonFunction
import com.xm5.connect.model.OperationMode
import com.xm5.connect.model.PairedBluetoothDevice
import com.xm5.connect.model.ProtocolLogEntry
import com.xm5.connect.model.QuickAccessAction
import com.xm5.connect.model.QuickAccessSlot
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import com.xm5.connect.model.VoiceAssistantMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn

/**
 * Single repository entrypoint consumed by the XM5 Connect UI.
 *
 * Real headphones are the default. The demo only runs when explicitly selected.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DualModeHeadphoneRepository(
    context: Context,
    private val demoRepo: DemoXm5Repository = DemoXm5Repository(),
    private val realRepo: RealXm5Repository = RealXm5Repository(context.applicationContext),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) : HeadphoneRepository {

    private val activeMode = MutableStateFlow(OperationMode.REAL_BLUETOOTH)

    private fun currentRepo(): HeadphoneRepository = when (activeMode.value) {
        OperationMode.DEMO -> demoRepo
        OperationMode.REAL_BLUETOOTH -> realRepo
    }

    override val state: StateFlow<HeadphoneState> = activeMode
        .flatMapLatest { mode ->
            val delegate = if (mode == OperationMode.DEMO) demoRepo else realRepo
            delegate.state.map { it.copy(operationMode = mode) }
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = realRepo.state.value
        )

    override val protocolLogs: StateFlow<List<ProtocolLogEntry>> = activeMode
        .flatMapLatest { mode ->
            if (mode == OperationMode.DEMO) demoRepo.protocolLogs else realRepo.protocolLogs
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = realRepo.protocolLogs.value
        )

    override val pairedDevices: StateFlow<List<PairedBluetoothDevice>> = activeMode
        .flatMapLatest { mode ->
            if (mode == OperationMode.DEMO) demoRepo.pairedDevices else realRepo.pairedDevices
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = realRepo.pairedDevices.value
        )

    override val quickAccessEvents: SharedFlow<QuickAccessAction> = activeMode
        .flatMapLatest { mode ->
            if (mode == OperationMode.DEMO) demoRepo.quickAccessEvents else realRepo.quickAccessEvents
        }
        .shareIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            replay = 0
        )

    override fun setOperationMode(mode: OperationMode) {
        if (activeMode.value == mode) return
        val currentColorway = state.value.colorway
        if (mode == OperationMode.DEMO) {
            realRepo.disconnect()
            demoRepo.setColorway(currentColorway)
        } else {
            realRepo.setColorway(currentColorway)
            realRepo.refreshPairedDevices()
        }
        activeMode.value = mode
    }

    override fun refreshPairedDevices() = currentRepo().refreshPairedDevices()

    override fun connect(address: String?) = currentRepo().connect(address)

    override fun disconnect() = currentRepo().disconnect()

    override fun setColorway(colorway: HeadphoneColorway) {
        // Keep colorway consistent across both modes
        demoRepo.setColorway(colorway)
        realRepo.setColorway(colorway)
    }

    override fun setAmbientSound(mode: AmbientSoundMode, level: Int, focusOnVoice: Boolean) =
        currentRepo().setAmbientSound(mode, level, focusOnVoice)

    override fun setEqPreset(preset: EqPreset) = currentRepo().setEqPreset(preset)

    override fun setCustomEq(bands: List<Int>, clearBass: Int, useManual: Boolean) =
        currentRepo().setCustomEq(bands, clearBass, useManual)

    override fun setDseeExtreme(enabled: Boolean) = currentRepo().setDseeExtreme(enabled)

    override fun setSpeakToChat(
        enabled: Boolean,
        sensitivity: SpeakToChatSensitivity,
        duration: SpeakToChatDuration
    ) = currentRepo().setSpeakToChat(enabled, sensitivity, duration)

    override fun setMultipointEnabled(enabled: Boolean) = currentRepo().setMultipointEnabled(enabled)

    override fun switchActiveAudioDevice(macAddress: String) =
        currentRepo().switchActiveAudioDevice(macAddress)

    override fun togglePlaybackLock(macAddress: String) =
        currentRepo().togglePlaybackLock(macAddress)

    override fun setConnectionQuality(mode: ConnectionQualityMode) =
        currentRepo().setConnectionQuality(mode)

    override fun setTouchSensor(enabled: Boolean) = currentRepo().setTouchSensor(enabled)

    override fun setNcAmbButtonFunction(func: NcAmbButtonFunction) =
        currentRepo().setNcAmbButtonFunction(func)

    override fun setPauseWhenTakenOff(enabled: Boolean) =
        currentRepo().setPauseWhenTakenOff(enabled)

    override fun setVoiceAssistant(mode: VoiceAssistantMode) =
        currentRepo().setVoiceAssistant(mode)

    override fun setQuickAccess(doublePress: QuickAccessSlot, triplePress: QuickAccessSlot) =
        currentRepo().setQuickAccess(doublePress, triplePress)

    override fun setQuickAccessActions(
        doubleAction: QuickAccessAction,
        tripleAction: QuickAccessAction
    ) {
        demoRepo.setQuickAccessActions(doubleAction, tripleAction)
        realRepo.setQuickAccessActions(doubleAction, tripleAction)
    }

    override fun simulateQuickAccessTrigger(isTriplePress: Boolean) =
        currentRepo().simulateQuickAccessTrigger(isTriplePress)

    override fun setOnQuickAccessActionTriggered(callback: ((QuickAccessAction) -> Unit)?) {
        demoRepo.setOnQuickAccessActionTriggered(callback)
        realRepo.setOnQuickAccessActionTriggered(callback)
    }

    override fun exportDiagnosticsReport(): String = currentRepo().exportDiagnosticsReport()

    override fun setAutoPowerOff(mode: AutoPowerOffMode) = currentRepo().setAutoPowerOff(mode)

    override fun setVoiceGuidance(enabled: Boolean, volume: Int) =
        currentRepo().setVoiceGuidance(enabled, volume)

    override fun powerOff() = currentRepo().powerOff()

    override fun toggleAdaptiveSoundPreview(enabled: Boolean) =
        currentRepo().toggleAdaptiveSoundPreview(enabled)

    override fun clearLogs() = currentRepo().clearLogs()
}
