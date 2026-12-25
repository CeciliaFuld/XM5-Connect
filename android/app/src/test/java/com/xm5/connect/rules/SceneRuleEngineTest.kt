package com.xm5.connect.rules

import com.xm5.connect.data.SceneRuleEntity
import com.xm5.connect.sync.AutomaticScenes
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.AutoPowerOffMode
import com.xm5.connect.model.ConnectionQualityMode
import com.xm5.connect.model.EqPreset
import com.xm5.connect.ui.model.Preset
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneRuleEngineTest {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun sharedAutomaticScenesRespectOnlyTheCurrentWindow() = runTest {
        val repo = FakeHeadphoneRepository()
        val engine = SceneRuleEngine(repo, null, AdaptiveActivityDetector(null), { error("unexpected phone playback") })
        val automatic = AutomaticScenes(this, engine)
        val (still, walk) = engine.rules.value
        automatic.submit(walk, true)
        advanceTimeBy(299)
        automatic.submit(still, false)
        advanceUntilIdle()
        assertEquals(1, repo.ambientCalls)
        assertEquals(AmbientSoundMode.NOISE_CANCELING, repo.state.value.ambientSoundMode)

        engine.moveRule(walk.id, -1)
        val (higher, lower) = engine.rules.value
        automatic.submit(lower, false)
        automatic.submit(higher, true)
        advanceUntilIdle()
        assertEquals(2, repo.ambientCalls)
        assertEquals(AmbientSoundMode.AMBIENT_SOUND, repo.state.value.ambientSoundMode)

        advanceTimeBy(300_000)
        automatic.submit(lower.copy(autoPlayMedia = true), false)
        advanceUntilIdle()
        assertEquals(3, repo.ambientCalls)
        assertEquals(3, repo.eqCalls)
        assertEquals(AmbientSoundMode.NOISE_CANCELING, repo.state.value.ambientSoundMode)

        automatic.submit(higher, false)
        automatic.cancel()
        advanceUntilIdle()
        assertEquals(3, repo.ambientCalls)
    }


    @Test fun sharedPresetFollowsRenameAndSkipsRemovedCurvesWithoutChangingOtherSettings() {
        val repo = FakeHeadphoneRepository()
        var active: String? = null
        var preset: Preset? = Preset("321", "听歌", curve = listOf(-3, 1, 3, 2, 3, 1))
        val engine = SceneRuleEngine(repo, null, AdaptiveActivityDetector(null), { false },
            resolveEq = { id -> preset?.takeIf { it.id == id } }, markEq = { active = it })
        val rule = engine.rules.value.first()
        engine.changeRuleEq(rule.id, "321")
        preset = preset!!.copy(name = "日常", curve = listOf(-4, 1, 3, 2, 3, 0))
        assertTrue(engine.triggerSceneManually(rule.id))
        assertEquals("321", active)
        assertEquals(listOf(-4, 1, 3, 2, 3), repo.state.value.eqBands)
        assertEquals(0, repo.state.value.clearBass)
        assertTrue(repo.useManual)
        preset = null
        assertFalse(engine.triggerSceneManually(rule.id))
        assertEquals(1, repo.ambientCalls)
        assertEquals(1, repo.eqCalls)
    }

    @Test fun realScenesCannotRunOfflineOrBeforeRequiredReadbacks() {
        val repo = FakeHeadphoneRepository()
        val engine = SceneRuleEngine(repo, null, AdaptiveActivityDetector(null), { error("must not play") })
        val rule = "scene_commute_autoplay"
        val state = HeadphoneState(operationMode = OperationMode.REAL_BLUETOOTH)
        repo.setState(state)
        assertFalse(engine.triggerSceneManually(rule))
        repo.setState(state.copy(connectionState = com.xm5.connect.model.ConnectionState.CONNECTED,
            ambientReported = true, reportedSettings = setOf(0x6617)))
        assertFalse(engine.triggerSceneManually(rule))
        assertEquals(0, repo.ambientCalls)
        assertEquals(0, repo.eqCalls)
        assertEquals(0, repo.speakToChatCalls)
    }

    private class FakeHeadphoneRepository : HeadphoneRepository {
        private val _state = MutableStateFlow(HeadphoneState())
        fun setState(value: HeadphoneState) { _state.value = value }
        override val state: StateFlow<HeadphoneState> = _state
        override val protocolLogs: StateFlow<List<ProtocolLogEntry>> = MutableStateFlow(emptyList())
        override val pairedDevices: StateFlow<List<PairedBluetoothDevice>> = MutableStateFlow(emptyList())
        override val quickAccessEvents: SharedFlow<QuickAccessAction> = MutableSharedFlow()

        var ambientCalls = 0
        var eqCalls = 0
        var speakToChatCalls = 0

        override fun setOperationMode(mode: OperationMode) = Unit
        override fun refreshPairedDevices() = Unit
        override fun connect(address: String?) = Unit
        override fun disconnect() = Unit
        override fun setColorway(colorway: HeadphoneColorway) = Unit

        override fun setAmbientSound(mode: AmbientSoundMode, level: Int, focusOnVoice: Boolean) {
            ambientCalls++
            _state.update {
                it.copy(
                    ambientSoundMode = mode,
                    ambientSoundLevel = level,
                    focusOnVoice = focusOnVoice
                )
            }
        }

        override fun setEqPreset(preset: EqPreset) {
            eqCalls++
            _state.update { it.copy(eqPreset = preset) }
        }

        var useManual = false
        override fun setCustomEq(bands: List<Int>, clearBass: Int, useManual: Boolean) {
            eqCalls++
            this.useManual = useManual
            _state.update { it.copy(eqBands = bands, clearBass = clearBass) }
        }
        override fun setDseeExtreme(enabled: Boolean) = Unit

        override fun setSpeakToChat(
            enabled: Boolean,
            sensitivity: SpeakToChatSensitivity,
            duration: SpeakToChatDuration
        ) {
            speakToChatCalls++
            _state.update {
                it.copy(
                    speakToChatEnabled = enabled,
                    speakToChatSensitivity = sensitivity,
                    speakToChatDuration = duration
                )
            }
        }

        override fun setMultipointEnabled(enabled: Boolean) = Unit
        override fun switchActiveAudioDevice(macAddress: String) = Unit
        override fun togglePlaybackLock(macAddress: String) = Unit
        override fun setConnectionQuality(mode: ConnectionQualityMode) = Unit
        override fun setTouchSensor(enabled: Boolean) = Unit
        override fun setNcAmbButtonFunction(func: NcAmbButtonFunction) = Unit
        override fun setPauseWhenTakenOff(enabled: Boolean) = Unit
        override fun setVoiceAssistant(mode: VoiceAssistantMode) = Unit
        override fun setQuickAccess(doublePress: QuickAccessSlot, triplePress: QuickAccessSlot) = Unit
        override fun setQuickAccessActions(doubleAction: QuickAccessAction, tripleAction: QuickAccessAction) = Unit
        override fun simulateQuickAccessTrigger(isTriplePress: Boolean) = Unit
        override fun setOnQuickAccessActionTriggered(callback: ((QuickAccessAction) -> Unit)?) = Unit
        override fun exportDiagnosticsReport(): String = ""
        override fun setAutoPowerOff(mode: AutoPowerOffMode) = Unit
        override fun setVoiceGuidance(enabled: Boolean, volume: Int) = Unit
        override fun powerOff() = Unit

        override fun toggleAdaptiveSoundPreview(enabled: Boolean) {
            _state.update { it.copy(adaptiveSoundPreviewEnabled = enabled) }
        }

        override fun clearLogs() = Unit
    }

    @Test
    fun `activity matching applies expected NC AMB and EQ presets to repository`() {
        val repo = FakeHeadphoneRepository()
        val detector = AdaptiveActivityDetector(context = null)
        val engine = SceneRuleEngine(
            repository = repo,
            dao = null,
            activityDetector = detector,
            mediaDispatcher = { true }
        )

        // Walking -> Ambient Sound 12 + Focus on Voice
        engine.setActivityOverride(UserActivityState.WALKING)
        assertEquals(UserActivityState.WALKING, engine.adaptiveActivity.value)
        assertTrue(engine.isManualActivityOverride.value)
        assertEquals(AmbientSoundMode.AMBIENT_SOUND, repo.state.value.ambientSoundMode)
        assertEquals(12, repo.state.value.ambientSoundLevel)
        assertTrue(repo.state.value.focusOnVoice)

        // Running -> Ambient Sound 16
        engine.setActivityOverride(UserActivityState.RUNNING)
        assertEquals(AmbientSoundMode.AMBIENT_SOUND, repo.state.value.ambientSoundMode)
        assertEquals(16, repo.state.value.ambientSoundLevel)
        assertFalse(repo.state.value.focusOnVoice)

        // In vehicle -> Noise Canceling + Bass Boost
        engine.setActivityOverride(UserActivityState.IN_VEHICLE)
        assertEquals(AmbientSoundMode.NOISE_CANCELING, repo.state.value.ambientSoundMode)
        assertEquals(EqPreset.BASS_BOOST, repo.state.value.eqPreset)
        assertTrue(engine.recentTriggers.value.isNotEmpty())
    }

    @Test
    fun `pause suppression and disabled rule prevent automatic headphone updates`() {
        val repo = FakeHeadphoneRepository()
        val detector = AdaptiveActivityDetector(context = null)
        val engine = SceneRuleEngine(
            repository = repo,
            dao = null,
            activityDetector = detector,
            mediaDispatcher = { true }
        )

        // Pause the engine -> activity override updates detector state, but suppresses repository calls
        engine.setPaused(true)
        assertTrue(engine.isPaused.value)
        val appliedWhilePaused = engine.evaluateActivity(UserActivityState.WALKING)
        assertNull(appliedWhilePaused)
        assertEquals(0, repo.ambientCalls)

        // Resume engine, but disable walking rule -> walking should not match
        engine.setPaused(false)
        engine.toggleRule("adaptive_walking", enabled = false)
        assertNull(engine.evaluateActivity(UserActivityState.WALKING))
        assertEquals(0, repo.ambientCalls)

        // Re-enable walking rule -> now matches and updates repo
        engine.toggleRule("adaptive_walking", enabled = true)
        val matched = engine.evaluateActivity(UserActivityState.WALKING)
        assertNotNull(matched)
        assertEquals("adaptive_walking", matched!!.id)
        assertEquals(1, repo.ambientCalls)

        // Disabling entire engine suppresses automatic evaluation as well
        engine.setEngineEnabled(false)
        assertNull(engine.evaluateActivity(UserActivityState.RUNNING))
        assertEquals(1, repo.ambientCalls)
    }

    @Test
    fun `manual scene trigger applies audio settings and dispatches media play`() {
        val repo = FakeHeadphoneRepository()
        var mediaDispatchCount = 0
        val engine = SceneRuleEngine(
            repository = repo,
            dao = null,
            activityDetector = AdaptiveActivityDetector(null),
            mediaDispatcher = {
                mediaDispatchCount++
                true
            }
        )

        // Commute auto-play triggers NC + Bass Boost + media play
        assertTrue(engine.triggerSceneManually("scene_commute_autoplay"))
        assertEquals(AmbientSoundMode.NOISE_CANCELING, repo.state.value.ambientSoundMode)
        assertEquals(EqPreset.BASS_BOOST, repo.state.value.eqPreset)
        assertEquals(1, mediaDispatchCount)

        // Focus office triggers NC + Speak-to-Chat enabled, no media play
        assertTrue(engine.triggerSceneManually("scene_focus_office"))
        assertTrue(repo.state.value.speakToChatEnabled)
        assertEquals(1, mediaDispatchCount)

        // Unknown rule returns false safely
        assertFalse(engine.triggerSceneManually("non_existent_rule"))
    }

    @Test
    fun `JSON export and import perform lossless round-trip and reject invalid JSON`() {
        val repo = FakeHeadphoneRepository()
        val engine = SceneRuleEngine(
            repository = repo,
            dao = null,
            activityDetector = AdaptiveActivityDetector(null),
            mediaDispatcher = { true }
        )

        // Toggle one rule and export
        engine.toggleRule("scene_wear_resume", enabled = true)
        val originalRules = engine.rules.value
        val exportedJson = engine.exportRulesJson()
        assertTrue(exportedJson.contains("\"scene_wear_resume\""))
        assertTrue(exportedJson.contains("通勤自动播放"))

        // Import into a second engine instance and compare exact equality
        val engine2 = SceneRuleEngine(
            repository = FakeHeadphoneRepository(),
            dao = null,
            activityDetector = AdaptiveActivityDetector(null),
            mediaDispatcher = { true }
        )
        engine2.toggleRule("adaptive_still", enabled = false) // diverge before import
        assertTrue(engine2.importRulesJson(exportedJson))
        assertEquals(originalRules, engine2.rules.value)

        // Malformed JSON or empty array must return false and preserve existing rules
        assertFalse(engine2.importRulesJson("{broken json"))
        assertFalse(engine2.importRulesJson("""{"version":1,"rules":[]}"""))
        assertEquals(originalRules, engine2.rules.value)

        // Custom single-rule JSON import works cleanly
        val customRule = SceneRuleEntity(
            id = "custom_study",
            title = "自习室 \"静音\" 模式",
            category = SceneRuleEngine.CATEGORY_SCENE,
            triggerType = "WIFI",
            triggerValue = "Library_5G",
            triggerSummary = "连接 Library_5G",
            actionSummary = "降噪 + 放松 EQ",
            targetAmbientMode = AmbientSoundMode.NOISE_CANCELING.name,
            targetAmbientLevel = 0,
            targetFocusOnVoice = false,
            targetEqPreset = EqPreset.RELAXED.name,
            enableSpeakToChat = false,
            autoPlayMedia = true,
            targetPackageName = "com.netease.cloudmusic",
            enabled = true,
            priority = 5
        )
        val encodedSingle = RuleJsonCodec.encodeRules(listOf(customRule))
        assertTrue(engine2.importRulesJson(encodedSingle))
        assertEquals(listOf(customRule), engine2.rules.value)
    }

    @Test
    fun `activity detector heuristic classifies STILL IN_VEHICLE WALKING and RUNNING`() {
        assertEquals(UserActivityState.STILL, AdaptiveActivityDetector.classifyFromMetrics(0, 0.04))
        assertEquals(UserActivityState.IN_VEHICLE, AdaptiveActivityDetector.classifyFromMetrics(0, 0.45))
        assertEquals(UserActivityState.WALKING, AdaptiveActivityDetector.classifyFromMetrics(5, 1.8))
        assertEquals(UserActivityState.RUNNING, AdaptiveActivityDetector.classifyFromMetrics(14, 7.5))
    }

    @Test
    fun `addCustomRule and deleteRule manage custom rules cleanly`() {
        val repo = FakeHeadphoneRepository()
        var dispatchedPackage: String? = null
        val engine = SceneRuleEngine(
            repository = repo,
            dao = null,
            activityDetector = AdaptiveActivityDetector(null),
            mediaDispatcher = { pkg ->
                dispatchedPackage = pkg
                true
            }
        )

        val initialCount = engine.rules.value.size
        val created = engine.addCustomRule(
            name = "图书馆晚自习",
            triggerType = "WIFI",
            triggerParam = "Campus_Library_5G",
            targetAmbientMode = AmbientSoundMode.NOISE_CANCELING,
            targetAmbientLevel = 0,
            targetFocusOnVoice = false,
            targetEqPreset = EqPreset.RELAXED,
            autoPlayPackage = "com.netease.cloudmusic"
        )

        assertTrue(created.id.startsWith("custom_"))
        assertEquals("图书馆晚自习", created.title)
        assertEquals(SceneRuleEngine.CATEGORY_SCENE, created.category)
        assertTrue(created.autoPlayMedia)
        assertEquals("com.netease.cloudmusic", created.targetPackageName)
        assertEquals(initialCount + 1, engine.rules.value.size)

        // Manual trigger on newly created custom rule applies NC + Relaxed EQ + package launch
        assertTrue(engine.triggerSceneManually(created.id))
        assertEquals(AmbientSoundMode.NOISE_CANCELING, repo.state.value.ambientSoundMode)
        assertEquals(EqPreset.RELAXED, repo.state.value.eqPreset)
        assertEquals("com.netease.cloudmusic", dispatchedPackage)

        // Deleting existing rule succeeds and removes it; deleting again returns false
        assertTrue(engine.deleteRule(created.id))
        assertEquals(initialCount, engine.rules.value.size)
        assertFalse(engine.triggerSceneManually(created.id))
        assertFalse(engine.deleteRule(created.id))
        assertFalse(engine.deleteRule("non_existent_id"))
    }
}
