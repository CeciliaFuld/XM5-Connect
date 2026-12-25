package com.xm5.connect.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.xm5.connect.capsule.DynamicCapsuleController
import com.xm5.connect.capsule.RealmeBackgroundHelper
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.OperationMode
import com.xm5.connect.ui.screens.AllDeviceSettingsScreen
import com.xm5.connect.ui.screens.ColorwayPickerDialog
import com.xm5.connect.ui.screens.DiscoverScreen
import com.xm5.connect.ui.screens.LdacSheet
import com.xm5.connect.ui.screens.DynamicCapsuleScreen
import com.xm5.connect.ui.screens.EditShortcutsSheet
import com.xm5.connect.ui.screens.EqualizerDetailSheet
import com.xm5.connect.ui.screens.LanSyncScreen
import com.xm5.connect.ui.screens.MenuScreen
import com.xm5.connect.ui.screens.MyDeviceScreen
import com.xm5.connect.ui.screens.PairedDevicePickerSheet
import com.xm5.connect.ui.screens.PowerOffConfirmDialog
import com.xm5.connect.ui.screens.ProtocolInspectorScreen
import com.xm5.connect.ui.screens.ScenesScreen
import com.xm5.connect.ui.screens.SettingsGroupId
import com.xm5.connect.ui.screens.SpeakToChatDetailSheet
import com.xm5.connect.ui.screens.VoiceSettingsScreen
import com.xm5.connect.ui.screens.Xm5GuideScreen
import com.xm5.connect.ui.theme.Xm5Colors
import com.xm5.connect.voice.VoiceAnnouncerManager

private enum class MainTab(
    val labelZh: String,
    val icon: ImageVector
) {
    MY_DEVICE("我的设备", Icons.Rounded.Headphones),
    SCENES("场景", Icons.Rounded.AutoAwesome),
    DISCOVER("兴趣探索", Icons.Rounded.Explore),
    MENU("菜单", Icons.Rounded.Menu)
}

private sealed interface ActiveSubScreen {
    data object None : ActiveSubScreen
    data class AllDeviceSettings(val initialGroup: SettingsGroupId?) : ActiveSubScreen
    data object Guide : ActiveSubScreen
    data object ProtocolInspector : ActiveSubScreen
    data object VoiceSettings : ActiveSubScreen
    data object DynamicCapsule : ActiveSubScreen
    data object LanSync : ActiveSubScreen
}

private fun requiredBluetoothPermissions(): Array<String> {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN
        )
    } else {
        emptyArray()
    }
}

private fun checkBluetoothPermissions(context: Context): Boolean {
    val perms = requiredBluetoothPermissions()
    if (perms.isEmpty()) return true
    return perms.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
}

@Composable
fun Xm5ConnectApp(viewModel: Xm5ViewModel) {
    val context = LocalContext.current
    val selectFinish: (com.xm5.connect.model.HeadphoneColorway) -> Unit = {
        Xm5Colors.select(context, it)
        viewModel.setColorway(it)
    }
    val lifecycleOwner = LocalLifecycleOwner.current

    val state by viewModel.headphoneState.collectAsState()
    val lanSyncState by viewModel.lanSyncState.collectAsState()
    androidx.compose.runtime.LaunchedEffect(viewModel, state.connectionState, state.ambientReported, lanSyncState.moving) {
        if (!state.received(0x6617) || lanSyncState.moving) return@LaunchedEffect
        var visible: android.widget.Toast? = null
        try {
            viewModel.settingFailures.collect { failure ->
                if (viewModel.currentFailure(failure)) {
                    visible?.cancel()
                    visible = android.widget.Toast.makeText(context, failure.message, android.widget.Toast.LENGTH_SHORT)
                    visible?.show()
                }
            }
        } finally {
            visible?.cancel()
        }
    }
    val mediaState by viewModel.mediaState.collectAsState()
    val protocolLogs by viewModel.protocolLogs.collectAsState()
    val pairedDevices by viewModel.pairedDevices.collectAsState()
    val shortcutOrder by viewModel.shortcutOrder.collectAsState()
    val hiddenShortcuts by viewModel.hiddenShortcuts.collectAsState()

    val analyticsSnapshot by viewModel.analyticsSnapshot.collectAsState()

    val rulesEngineEnabled by viewModel.rulesEngineEnabled.collectAsState()
    val rulesPaused by viewModel.rulesPaused.collectAsState()
    val adaptiveActivity by viewModel.adaptiveActivity.collectAsState()
    val isManualActivityOverride by viewModel.isManualActivityOverride.collectAsState()
    val sceneRules by viewModel.sceneRules.collectAsState()
    val recentRuleTriggers by viewModel.recentRuleTriggers.collectAsState()

    val voiceConfig by viewModel.voiceConfig.collectAsState()
    val isVoiceSpeaking by viewModel.isVoiceSpeaking.collectAsState()
    val currentUtterance by viewModel.currentUtterancePreview.collectAsState()
    val voiceRecentLogs by viewModel.voiceRecentLogs.collectAsState()
    val availableTtsEngines by viewModel.availableTtsEngines.collectAsState()
    val availableTtsVoices by viewModel.availableTtsVoices.collectAsState()
    val ttsStatus by viewModel.ttsStatus.collectAsState()

    val capsuleConfig by viewModel.capsuleConfig.collectAsState()
    val capsuleActiveMode by viewModel.capsuleActiveMode.collectAsState()
    val isCapsuleOverlayRunning by viewModel.isCapsuleOverlayRunning.collectAsState()
    val nativeCapsuleDiagnostics by viewModel.nativeCapsuleDiagnostics.collectAsState()


    var currentTab by remember { mutableStateOf(MainTab.MY_DEVICE) }
    var subScreen by remember { mutableStateOf<ActiveSubScreen>(ActiveSubScreen.None) }

    var showLdac by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var showEqSheet by remember { mutableStateOf(false) }
    var showSpeakToChatSheet by remember { mutableStateOf(false) }
    var showEditShortcutsSheet by remember { mutableStateOf(false) }
    var showDevicePickerSheet by remember { mutableStateOf(false) }
    var showColorwayDialog by remember { mutableStateOf(false) }
    var showPowerOffDialog by remember { mutableStateOf(false) }

    var hasBtPermission by remember { mutableStateOf(checkBluetoothPermissions(context)) }
    var hasNotificationListenerPermission by remember {
        mutableStateOf(VoiceAnnouncerManager.isNotificationListenerEnabled(context))
    }
    var canDrawOverlays by remember {
        mutableStateOf(DynamicCapsuleController.canDrawOverlays(context))
    }
    var isAccessibilityEnabled by remember {
        mutableStateOf(DynamicCapsuleController.isAccessibilityServiceEnabled(context))
    }
    var isIgnoringBatteryOptimizations by remember {
        mutableStateOf(RealmeBackgroundHelper.isIgnoringBatteryOptimizations(context))
    }
    var hasPostNotificationsPermission by remember {
        mutableStateOf(DynamicCapsuleController.hasPostNotificationsPermission(context))
    }
    var canPostPromotedNotifications by remember {
        mutableStateOf(DynamicCapsuleController.canPostPromotedNotifications(context))
    }

    val postNotificationsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPostNotificationsPermission = granted || DynamicCapsuleController.hasPostNotificationsPermission(context)
        canPostPromotedNotifications = DynamicCapsuleController.canPostPromotedNotifications(context)
        viewModel.refreshNativeCapsuleDiagnostics()
    }

    val requestPostNotificationsPermission = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            postNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            hasPostNotificationsPermission = true
        }
    }

    val btPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result.values.all { it } || checkBluetoothPermissions(context)
        hasBtPermission = granted
        if (granted) {
            viewModel.openSession(true)
            viewModel.refreshPairedDevices()
        }
    }

    val requestBluetoothPermissions = {
        val perms = requiredBluetoothPermissions()
        if (perms.isNotEmpty()) {
            btPermissionLauncher.launch(perms)
        } else {
            hasBtPermission = true
            viewModel.refreshPairedDevices()
        }
    }

    // Refresh permissions and real system media state whenever activity resumes
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasBtPermission = checkBluetoothPermissions(context)
                hasNotificationListenerPermission = VoiceAnnouncerManager.isNotificationListenerEnabled(context)
                canDrawOverlays = DynamicCapsuleController.canDrawOverlays(context)
                isAccessibilityEnabled = DynamicCapsuleController.isAccessibilityServiceEnabled(context)
                isIgnoringBatteryOptimizations = RealmeBackgroundHelper.isIgnoringBatteryOptimizations(context)
                hasPostNotificationsPermission = DynamicCapsuleController.hasPostNotificationsPermission(context)
                canPostPromotedNotifications = DynamicCapsuleController.canPostPromotedNotifications(context)
                viewModel.refreshNativeCapsuleDiagnostics()
                viewModel.refreshTtsEnginesAndVoices()
                viewModel.refreshMediaState()
                if (hasBtPermission) {
                    viewModel.refreshPairedDevices()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = subScreen != ActiveSubScreen.None) {
        subScreen = ActiveSubScreen.None
    }

    val openDevicePicker = {
        hasBtPermission = checkBluetoothPermissions(context)
        if (hasBtPermission) {
            viewModel.refreshPairedDevices()
        }
        showDevicePickerSheet = true
    }

    val toggleOperationMode = {
        val target = if (state.operationMode == OperationMode.DEMO) {
            OperationMode.REAL_BLUETOOTH
        } else {
            OperationMode.DEMO
        }
        viewModel.setOperationMode(target)
        if (target == OperationMode.REAL_BLUETOOTH) {
            hasBtPermission = checkBluetoothPermissions(context)
            if (hasBtPermission) {
                viewModel.refreshPairedDevices()
            }
        }
    }

    val selectOperationMode: (OperationMode) -> Unit = { target ->
        viewModel.setOperationMode(target)
        if (target == OperationMode.REAL_BLUETOOTH) {
            hasBtPermission = checkBluetoothPermissions(context)
            if (hasBtPermission) {
                viewModel.refreshPairedDevices()
            }
        }
    }

    // Combine adaptive activity label into state shown on MyDevice adaptive card
    val displayHeadphoneState = remember(state, adaptiveActivity, rulesEngineEnabled) {
        state.copy(
            adaptiveSoundPreviewEnabled = rulesEngineEnabled,
            adaptiveSoundStatusText = adaptiveActivity.labelZh
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Xm5Colors.Background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (subScreen == ActiveSubScreen.None) {
                Column(Modifier.background(Xm5Colors.BarSurface).navigationBarsPadding()) {
                    HorizontalDivider(color = Xm5Colors.CardBorder, thickness = 1.dp)
                    Row(Modifier.fillMaxWidth().height(64.dp).selectableGroup()) {
                        MainTab.entries.forEach { tab ->
                            val active = currentTab == tab
                            Column(Modifier.weight(1f).fillMaxHeight()
                                .selectable(active, role = Role.Tab) { currentTab = tab },
                                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(tab.icon, null, Modifier.size(20.dp),
                                    tint = if (active) Xm5Colors.SonyBlue else Xm5Colors.TextMuted)
                                Spacer(Modifier.height(5.dp))
                                Text(tab.labelZh, fontSize = 11.sp, lineHeight = 15.sp,
                                    color = if (active) Xm5Colors.TextPrimary else Xm5Colors.TextSecondary)
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .then(
                    if (subScreen != ActiveSubScreen.None) {
                        Modifier.navigationBarsPadding()
                    } else {
                        Modifier
                    }
                )
        ) {
            when (val active = subScreen) {
                is ActiveSubScreen.AllDeviceSettings -> {
                    AllDeviceSettingsScreen(
                        state = displayHeadphoneState,
                        mediaState = mediaState,
                        initialExpandedGroup = active.initialGroup,
                        onBack = { subScreen = ActiveSubScreen.None },
                        onSetAmbientSound = viewModel::setAmbientSound,
                        onSetSpeakToChat = viewModel::setSpeakToChat,
                        onOpenEqDetail = { showEqSheet = true },
                        onSetDseeExtreme = viewModel::setDseeExtreme,
                        onSetSystemVolumePercent = viewModel::setSystemVolumePercent,
                        onSetMultipointEnabled = viewModel::setMultipointEnabled,
                        onSwitchAudioDevice = viewModel::switchActiveAudioDevice,
                        onTogglePlaybackLock = viewModel::togglePlaybackLock,
                        onSetConnectionQuality = viewModel::setConnectionQuality,
                        onOpenLdac = { showLdac = true },
                        onSetTouchSensor = viewModel::setTouchSensor,
                        onSetNcAmbButtonFunction = viewModel::setNcAmbButtonFunction,
                        onSetPauseWhenTakenOff = viewModel::setPauseWhenTakenOff,
                        onSetVoiceAssistant = viewModel::setVoiceAssistant,
                        onSetQuickAccess = viewModel::setQuickAccess,
                        onSetQuickAccessActions = viewModel::setQuickAccessActions,
                        onSimulateQuickAccessTrigger = viewModel::simulateQuickAccessTrigger,
                        onSetAutoPowerOff = viewModel::setAutoPowerOff,
                        onSetVoiceGuidance = viewModel::setVoiceGuidance,
                        onPowerOffClick = { showPowerOffDialog = true }
                    )
                }

                ActiveSubScreen.Guide -> {
                    Xm5GuideScreen(
                        onBack = { subScreen = ActiveSubScreen.None },
                        onJumpToSettingsGroup = { group ->
                            subScreen = ActiveSubScreen.AllDeviceSettings(group)
                        }
                    )
                }

                ActiveSubScreen.ProtocolInspector -> {
                    ProtocolInspectorScreen(
                        logs = protocolLogs,
                        onExportDiagnosticsReport = viewModel::exportDiagnosticsReport,
                        onClearLogs = viewModel::clearLogs,
                        onBack = { subScreen = ActiveSubScreen.None }
                    )
                }

                ActiveSubScreen.VoiceSettings -> {
                    VoiceSettingsScreen(
                        config = voiceConfig,
                        isSpeaking = isVoiceSpeaking,
                        currentUtterance = currentUtterance,
                        recentLogs = voiceRecentLogs,
                        ttsStatus = ttsStatus,
                        availableEngines = availableTtsEngines,
                        availableVoices = availableTtsVoices,
                        hasNotificationListenerPermission = hasNotificationListenerPermission,
                        onOpenNotificationSettings = {
                            VoiceAnnouncerManager.openNotificationListenerSettings(context)
                        },
                        onUpdateConfig = viewModel::updateVoiceConfig,
                        onToggleAllowedPackage = viewModel::toggleVoiceAllowedPackage,
                        onSelectCueStyle = viewModel::setVoiceCueStyle,
                        onPreviewChime = viewModel::previewVoiceChime,
                        onRefreshTts = viewModel::refreshTtsEnginesAndVoices,
                        onSelectTtsEngine = viewModel::setPreferredTtsEngine,
                        onSelectTtsVoice = viewModel::setPreferredTtsVoice,
                        onAnnounceTest = viewModel::announceTestVoiceMessage,
                        onSkipCurrent = viewModel::skipCurrentVoice,
                        onClearLogs = viewModel::clearVoiceLogs,
                        onBack = { subScreen = ActiveSubScreen.None }
                    )
                }

                ActiveSubScreen.DynamicCapsule -> {
                    DynamicCapsuleScreen(
                        config = capsuleConfig,
                        activeMode = capsuleActiveMode,
                        isOverlayRunning = isCapsuleOverlayRunning,
                        isPromotedOngoingSupported = DynamicCapsuleController.isPromotedOngoingSupported(),
                        hasPostNotificationsPermission = hasPostNotificationsPermission,
                        canPostPromotedNotifications = canPostPromotedNotifications,
                        nativeCapsuleDiagnostics = nativeCapsuleDiagnostics,
                        canDrawOverlays = canDrawOverlays,
                        isAccessibilityEnabled = isAccessibilityEnabled,
                        isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                        onToggleEnabled = viewModel::toggleDynamicCapsule,
                        onSelectCapsuleMode = viewModel::setCapsuleMode,
                        onRequestPostNotifications = requestPostNotificationsPermission,
                        onOpenPromotedNotificationSettings = {
                            DynamicCapsuleController.openPromotedNotificationSettings(context)
                        },
                        onOpenOverlaySettings = {
                            DynamicCapsuleController.openOverlayPermissionSettings(context)
                        },
                        onToggleAccessibilityElevation = viewModel::toggleCapsuleAccessibilityElevation,
                        onOpenAccessibilitySettings = {
                            DynamicCapsuleController.openAccessibilitySettings(context)
                        },
                        onOpenBatteryOptimizationSettings = {
                            RealmeBackgroundHelper.openBatteryOptimizationSettings(context)
                        },
                        onOpenRealmeAutoStartSettings = {
                            RealmeBackgroundHelper.openRealmeAutoStartSettings(context)
                        },
                        onUpdateConfig = viewModel::updateCapsuleConfig,
                        onPreviewConnectionPopup = viewModel::previewCapsuleConnectionPopup,
                        onPreviewVoiceWaveform = viewModel::previewCapsuleVoiceWaveform,
                        onBack = { subScreen = ActiveSubScreen.None }
                    )
                }

                ActiveSubScreen.LanSync -> {
                    LanSyncScreen(
                        syncState = lanSyncState,
                        onStartServer = viewModel::startLanSyncServer,
                        onStopServer = viewModel::stopLanSyncServer,
                        onHandoffControl = viewModel::requestControlHandoff,
                        onConfirm = viewModel.lanSyncServer::confirmPair,
                        onForget = viewModel.lanSyncServer::forget,
                        onScan = viewModel.lanSyncServer::scan,
                        onBack = { subScreen = ActiveSubScreen.None }
                    )
                }

                ActiveSubScreen.None -> {
                    when (currentTab) {
                        MainTab.MY_DEVICE -> MyDeviceScreen(
                            snapshot = analyticsSnapshot,
                            threshold = viewModel.chargeThreshold.collectAsState().value,
                            onThreshold = viewModel::changeChargeThreshold,
                            onUpdateAmbient = viewModel::setAmbientSound,
                            onSelectPreset = viewModel::setEqPreset,
                            onUpdateCustomEq = viewModel::setCustomEq,
                            onOpenLdac = { showLdac = true },
                            state = displayHeadphoneState,
                            mediaState = mediaState,
                            shortcutOrder = shortcutOrder,
                            hiddenShortcuts = hiddenShortcuts,
                            hasBluetoothPermission = hasBtPermission,
                            onOpenMenu = { currentTab = MainTab.MENU },
                            onPowerOffClick = { showPowerOffDialog = true },
                            onOpenGuide = { subScreen = ActiveSubScreen.Guide },
                            onToggleOperationMode = toggleOperationMode,
                            onOpenDevicePicker = openDevicePicker,
                            onOpenColorwayPicker = { showColorwayDialog = true },
                            onRequestBluetoothPermission = requestBluetoothPermissions,
                            onQuickConnectReal = {
                                if (!hasBtPermission) {
                                    requestBluetoothPermissions()
                                } else {
                                    if (viewModel.hasTarget()) viewModel.connect(null) else openDevicePicker()
                                }
                            },
                            onOpenAllSettings = {
                                subScreen = ActiveSubScreen.AllDeviceSettings(null)
                            },
                            onAmbientModeChange = { mode ->
                                val level = if (mode == AmbientSoundMode.AMBIENT_SOUND) {
                                    state.ambientSoundLevel.coerceAtLeast(1)
                                } else {
                                    state.ambientSoundLevel
                                }
                                viewModel.setAmbientSound(mode, level, state.focusOnVoice)
                            },
                            onToggleAdaptivePreview = viewModel::toggleAdaptiveSoundPreview,
                            onSwitchAudioDevice = viewModel::switchActiveAudioDevice,
                            onTogglePlaybackLock = viewModel::togglePlaybackLock,
                            onToggleSpeakToChat = { enabled ->
                                viewModel.setSpeakToChat(
                                    enabled,
                                    state.speakToChatSensitivity,
                                    state.speakToChatDuration
                                )
                            },
                            onOpenSpeakToChatDetail = { showSpeakToChatSheet = true },
                            onConnectionQualityChange = viewModel::setConnectionQuality,
                            onPreviousMedia = viewModel::previousMedia,
                            onPlayPauseMedia = viewModel::playPauseMedia,
                            onNextMedia = viewModel::nextMedia,
                            onVolumePercentChange = viewModel::setSystemVolumePercent,
                            voiceAnnouncementEnabled = voiceConfig.enabled,
                            onToggleVoiceAnnouncement = viewModel::setVoiceAnnouncementEnabled,
                            onOpenVoiceSettings = { subScreen = ActiveSubScreen.VoiceSettings },
                            dynamicCapsuleEnabled = capsuleConfig.enabled,
                            onToggleDynamicCapsule = viewModel::toggleDynamicCapsule,
                            onOpenDynamicCapsuleSettings = { subScreen = ActiveSubScreen.DynamicCapsule },
                            onOpenEditShortcuts = { showEditShortcutsSheet = true }
                        )

                        MainTab.SCENES -> ScenesScreen(
                            engineEnabled = rulesEngineEnabled,
                            isPaused = rulesPaused,
                            adaptiveActivity = adaptiveActivity,
                            isManualOverride = isManualActivityOverride,
                            rules = sceneRules,
                            recentTriggers = recentRuleTriggers,
                            onSetEngineEnabled = viewModel::setRulesEngineEnabled,
                            onSetPaused = viewModel::setRulesPaused,
                            onSetActivityOverride = viewModel::setActivityOverride,
                            onToggleRule = viewModel::toggleSceneRule,
                            onTriggerScene = viewModel::triggerSceneManually,
                            onAddCustomRule = viewModel::addCustomSceneRule,
                            onChangeRuleEq = viewModel.sceneRuleEngine::changeRuleEq,
                            onMoveRule = viewModel.sceneRuleEngine::moveRule,
                            onDeleteRule = viewModel::deleteSceneRule,
                            onExportRulesJson = viewModel::exportRulesJson,
                            onResetDefaultRules = viewModel::resetDefaultRules
                        )

                        MainTab.DISCOVER -> DiscoverScreen(
                            snapshot = analyticsSnapshot,
                            plays = viewModel.musicPlays.collectAsState().value,
                            listenerEnabled = hasNotificationListenerPermission,
                            grantAccess = { VoiceAnnouncerManager.openNotificationListenerSettings(context) },
                            onClearSampleData = viewModel::clearSampleAnalyticsData,
                            onExportListeningSummary = viewModel::exportListeningSummaryText
                        )

                        MainTab.MENU -> MenuScreen(
                            state = displayHeadphoneState,
                            protocolLogs = protocolLogs,
                            hasBluetoothPermission = hasBtPermission,
                            onSelectOperationMode = selectOperationMode,
                            onRequestBluetoothPermission = requestBluetoothPermissions,
                            onOpenDevicePicker = openDevicePicker,
                            onConnectQuick = {
                                if (state.operationMode == OperationMode.REAL_BLUETOOTH && !hasBtPermission) {
                                    requestBluetoothPermissions()
                                } else {
                                    if (viewModel.hasTarget()) viewModel.connect(null) else openDevicePicker()
                                }
                            },
                            onDisconnect = viewModel::disconnect,
                            connectionMode = viewModel.connectMode.collectAsState().value,
                            onConnectionMode = viewModel::changeConnectMode,
                            onSelectColorway = selectFinish,
                            onOpenProtocolInspector = {
                                subScreen = ActiveSubScreen.ProtocolInspector
                            },
                            onOpenGuide = { subScreen = ActiveSubScreen.Guide },
                            voiceEnabled = voiceConfig.enabled,
                            capsuleRunning = isCapsuleOverlayRunning || capsuleConfig.enabled,
                            lanSyncRunning = lanSyncState.isRunning,
                            lanConnectedClients = lanSyncState.connectedClients,
                            onOpenVoiceSettings = { subScreen = ActiveSubScreen.VoiceSettings },
                            onOpenDynamicCapsuleSettings = { subScreen = ActiveSubScreen.DynamicCapsule },
                            onOpenLanSyncSettings = { subScreen = ActiveSubScreen.LanSync }
                        )
                    }
                }
            }
        }
    }

    // Modal Bottom Sheets & Dialogs
    if (showLdac) {
        LdacSheet(displayHeadphoneState, viewModel::setConnectionQuality,
            viewModel::refreshLinkInfo, viewModel::switchActiveAudioDevice) {
            showLdac = false
        }
    }
    if (showEqSheet) {
        EqualizerDetailSheet(
            state = displayHeadphoneState,
            onDismiss = { showEqSheet = false },
            onSelectPreset = viewModel::setEqPreset,
            onUpdateCustomEq = viewModel::setCustomEq
        )
    }

    if (showSpeakToChatSheet) {
        SpeakToChatDetailSheet(
            state = displayHeadphoneState,
            onDismiss = { showSpeakToChatSheet = false },
            onUpdate = viewModel::setSpeakToChat
        )
    }

    if (showEditShortcutsSheet) {
        EditShortcutsSheet(
            shortcutOrder = shortcutOrder,
            hiddenShortcuts = hiddenShortcuts,
            onToggleVisibility = viewModel::toggleShortcutVisibility,
            onMoveUp = viewModel::moveShortcutUp,
            onMoveDown = viewModel::moveShortcutDown,
            onReset = viewModel::resetShortcuts,
            onDismiss = { showEditShortcutsSheet = false }
        )
    }

    if (showDevicePickerSheet) {
        PairedDevicePickerSheet(
            pairedDevices = pairedDevices,
            hasBluetoothPermission = hasBtPermission,
            onRequestPermission = requestBluetoothPermissions,
            onRefresh = viewModel::refreshPairedDevices,
            onSelectDevice = { device ->
                viewModel.setOperationMode(OperationMode.REAL_BLUETOOTH)
                viewModel.connect(device.address)
                showDevicePickerSheet = false
            },
            onDismiss = { showDevicePickerSheet = false }
        )
    }

    if (showColorwayDialog) {
        ColorwayPickerDialog(
            currentColorway = state.colorway,
            onSelect = selectFinish,
            onDismiss = { showColorwayDialog = false }
        )
    }

    if (showPowerOffDialog) {
        PowerOffConfirmDialog(
            deviceName = state.deviceName,
            onConfirm = viewModel::powerOff,
            onDismiss = { showPowerOffDialog = false }
        )
    }
}
