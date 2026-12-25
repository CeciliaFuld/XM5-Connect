package com.xm5.connect.capsule

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.voice.VoiceAnnouncerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Pure Android-View Dynamic Island / Live Capsule overlay renderer tuned for realme GT6's
 * centered front-camera punch-hole (`LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`).
 *
 * Uses native Android Views + [ValueAnimator] + [OvershootInterpolator] + [CapsuleWaveformView]
 * so it runs reliably inside both [DynamicCapsuleService] (`TYPE_APPLICATION_OVERLAY`) and
 * [CapsuleAccessibilityService] (`TYPE_ACCESSIBILITY_OVERLAY`) without Compose lifecycle issues.
 */
class DynamicCapsuleOverlayRenderer(
    private val context: Context,
    private val windowType: Int
) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var scope: CoroutineScope? = null
    private var collectorJob: Job? = null
    private var morphAnimator: ValueAnimator? = null
    private var isAttached = false

    private var rootFrame: FrameLayout? = null
    private var pillContainer: FrameLayout? = null
    private var pillBackground: GradientDrawable? = null
    private var windowParams: WindowManager.LayoutParams? = null

    // Mode sub-layouts
    private var compactRow: LinearLayout? = null
    private var compactModeBadge: TextView? = null
    private var compactBatteryText: TextView? = null

    private var connectionRow: LinearLayout? = null
    private var connectionTitle: TextView? = null
    private var connectionSubtitle: TextView? = null
    private var connectionBatteryBadge: TextView? = null


    private var voiceRow: LinearLayout? = null
    private var waveformView: CapsuleWaveformView? = null

    private var currentWidthPx = 0
    private var currentHeightPx = 0
    private var currentRadiusPx = 0f

    fun attach(): Boolean {
        if (isAttached) return true

        val root = buildViewHierarchy()
        val cfg = DynamicCapsuleController.config.value
        val params = createLayoutParams(cfg)

        return try {
            windowManager.addView(root, params)
            rootFrame = root
            windowParams = params
            isAttached = true
            startObservingState()
            true
        } catch (_: Throwable) {
            cleanupViews()
            false
        }
    }

    fun detach() {
        morphAnimator?.cancel()
        morphAnimator = null
        collectorJob?.cancel()
        collectorJob = null
        scope?.cancel()
        scope = null
        waveformView?.stopAnimating()

        val root = rootFrame
        if (isAttached && root != null) {
            runCatching { windowManager.removeViewImmediate(root) }
        }
        isAttached = false
        cleanupViews()
    }

    private fun startObservingState() {
        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = uiScope
        collectorJob = uiScope.launch {
            combine(
                DynamicCapsuleController.config,
                DynamicCapsuleController.activeMode,
                DynamicCapsuleController.headphoneState,
                VoiceAnnouncerManager.config,
                VoiceAnnouncerManager.currentUtterancePreview,
                DynamicCapsuleController.voicePreviewOverride
            ) { values ->
                val cfg = values[0] as CapsuleConfig
                val mode = values[1] as CapsuleUiMode
                val hp = values[2] as HeadphoneState
                val voiceCfg = values[3] as com.xm5.connect.voice.VoiceConfig
                val livePreview = values[4] as String?
                val overridePreview = values[5] as String?
                RenderSnapshot(
                    config = cfg,
                    mode = mode,
                    headphoneState = hp,
                    voiceEnabled = voiceCfg.enabled,
                    voiceText = overridePreview ?: livePreview
                )
            }.collect { snapshot ->
                render(snapshot)
            }
        }
    }

    private data class RenderSnapshot(
        val config: CapsuleConfig,
        val mode: CapsuleUiMode,
        val headphoneState: HeadphoneState,
        val voiceEnabled: Boolean,
        val voiceText: String?
    )

    private fun render(snapshot: RenderSnapshot) {
        val root = rootFrame ?: return
        val params = windowParams ?: return

        // Update screen position around punch-hole
        val targetX = dp(snapshot.config.offsetXdp)
        val targetY = dp(snapshot.config.offsetYdp)
        val noTouch = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        // Only the connection reminder accepts a tap to dismiss.
        val flags = if (snapshot.mode == CapsuleUiMode.CONNECTION_POPUP) params.flags and noTouch.inv()
            else params.flags or noTouch
        if (params.x != targetX || params.y != targetY || params.flags != flags) {
            params.flags = flags
            params.x = targetX
            params.y = targetY
            runCatching { windowManager.updateViewLayout(root, params) }
        }

        if (snapshot.mode == CapsuleUiMode.HIDDEN) {
            root.visibility = View.GONE
            waveformView?.stopAnimating()
            return
        }

        root.visibility = View.VISIBLE
        bindContent(snapshot)

        val targetW: Int
        val targetH: Int
        val targetRadius: Float
        when (snapshot.mode) {
            CapsuleUiMode.COMPACT_STATUS -> {
                targetW = dp(snapshot.config.pillWidthDp)
                targetH = dp(34)
                targetRadius = dpF(17f)
            }
            CapsuleUiMode.CONNECTION_POPUP -> {
                targetW = dp(276)
                targetH = dp(64)
                targetRadius = dpF(28f)
            }
            CapsuleUiMode.VOICE_READING -> {
                targetW = dp(110)
                targetH = dp(44)
                targetRadius = dpF(28f)
            }
            CapsuleUiMode.HIDDEN -> return
        }

        compactRow?.visibility = if (snapshot.mode == CapsuleUiMode.COMPACT_STATUS) View.VISIBLE else View.GONE
        connectionRow?.visibility = if (snapshot.mode == CapsuleUiMode.CONNECTION_POPUP) View.VISIBLE else View.GONE
        voiceRow?.visibility = if (snapshot.mode == CapsuleUiMode.VOICE_READING) View.VISIBLE else View.GONE

        if (snapshot.mode == CapsuleUiMode.VOICE_READING) {
            waveformView?.startAnimating()
        } else {
            waveformView?.stopAnimating()
        }

        animatePillDimensions(targetW, targetH, targetRadius)
    }

    private fun bindContent(snapshot: RenderSnapshot) {
        val hp = snapshot.headphoneState
        val art = CapsuleArt.get(context, hp.colorway)
        for (view in models) {
            if (view.tag != hp.colorway) {
                view.setImageBitmap(art.model)
                view.tag = hp.colorway
            }
        }
        val batteryText = "${if (hp.batteryLevel < 0) "—" else "${hp.batteryLevel}%"}"
        val batteryColor = when {
            hp.batteryLevel < 0 -> Color.parseColor("#999CA6")
            hp.batteryLevel <= 20 -> Color.parseColor("#EF4444")
            hp.batteryLevel <= 40 -> Color.parseColor("#F59E0B")
            else -> Color.parseColor("#5FD38A")
        }

        // Compact pill
        compactModeBadge?.apply {
            visibility = if (snapshot.config.pillWidthDp >= 148) View.VISIBLE else View.GONE
            text = when (hp.ambientSoundMode) {
                AmbientSoundMode.NOISE_CANCELING -> "降噪"
                AmbientSoundMode.AMBIENT_SOUND -> "环境"
                AmbientSoundMode.OFF -> "关闭"
            }
            setTextColor(
                when (hp.ambientSoundMode) {
                    AmbientSoundMode.NOISE_CANCELING -> Color.parseColor("#D9BF94")
                    AmbientSoundMode.AMBIENT_SOUND -> Color.parseColor("#5FD38A")
                    AmbientSoundMode.OFF -> Color.parseColor("#9CA3AF")
                }
            )
        }
        compactBatteryText?.apply {
            text = batteryText
            setTextColor(batteryColor)
        }

        // Connection popup
        val codec = hp.codec.name.takeUnless { it == "UNKNOWN" }
        connectionTitle?.text = hp.deviceName
        connectionSubtitle?.text = listOfNotNull(modeDisplayLabel(hp.ambientSoundMode), codec).joinToString(" · ")
        connectionBatteryBadge?.apply {
            text = batteryText
            setTextColor(batteryColor)
        }

    }

    private fun animatePillDimensions(targetW: Int, targetH: Int, targetRadius: Float) {
        val container = pillContainer ?: return
        val bg = pillBackground ?: return

        if (currentWidthPx == 0 || currentHeightPx == 0) {
            currentWidthPx = targetW
            currentHeightPx = targetH
            currentRadiusPx = targetRadius
            container.layoutParams = FrameLayout.LayoutParams(targetW, targetH).apply {
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            }
            bg.cornerRadius = targetRadius
            return
        }

        if (currentWidthPx == targetW && currentHeightPx == targetH) return

        val startW = currentWidthPx
        val startH = currentHeightPx
        val startR = currentRadiusPx

        morphAnimator?.cancel()
        morphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = OvershootInterpolator(0.75f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val w = (startW + (targetW - startW) * f).roundToInt().coerceAtLeast(dp(80))
                val h = (startH + (targetH - startH) * f).roundToInt().coerceAtLeast(dp(28))
                val r = (startR + (targetRadius - startR) * f).coerceAtLeast(dpF(12f))
                currentWidthPx = w
                currentHeightPx = h
                currentRadiusPx = r

                val lp = container.layoutParams
                if (lp != null) {
                    lp.width = w
                    lp.height = h
                    container.layoutParams = lp
                }
                bg.cornerRadius = r
            }
            start()
        }
    }

    private val models = mutableListOf<ImageView>()

    private fun modelView() = ImageView(context).also { models.add(it) }

    private fun buildViewHierarchy(): FrameLayout {
        models.clear()
        val root = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            clipChildren = false
            clipToPadding = false
        }

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.parseColor("#F50B0B0D"))
            setStroke(dp(1), Color.parseColor("#2AFFFFFF"))
            cornerRadius = dpF(17f)
        }
        pillBackground = bg

        val pill = FrameLayout(context).apply {
            background = bg
            elevation = dpF(10f)
            isFocusable = false
        }
        pillContainer = pill

        // 1. Compact Status Pill (leaves center gap around realme GT6 punch-hole)
        val compact = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(10), 0)
        }
        val compactLeft = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        compactLeft.addView(modelView(), LinearLayout.LayoutParams(dp(24), dp(24)).apply {
            marginEnd = dp(5)
        })
        val modeBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            text = "降噪"
            setTextColor(Color.parseColor("#D9BF94"))
            maxLines = 1
        }
        compactModeBadge = modeBadge
        compactLeft.addView(modeBadge)

        val cutoutSpacer = View(context)
        val batteryTv = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            text = "86%"
            setTextColor(Color.parseColor("#5FD38A"))
            maxLines = 1
            gravity = Gravity.END
        }
        compactBatteryText = batteryTv

        compact.addView(compactLeft, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        compact.addView(cutoutSpacer, LinearLayout.LayoutParams(dp(28), dp(1)))
        compact.addView(batteryTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        compactRow = compact

        // 2. Connection Popup
        val conn = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            visibility = View.GONE
            setOnClickListener { DynamicCapsuleController.collapseToCompact() }
        }
        conn.addView(modelView(), LinearLayout.LayoutParams(dp(44), dp(44)).apply {
            marginEnd = dp(12)
        })

        val connTextCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val connTitle = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        connectionTitle = connTitle
        val connSub = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor("#9CA3AF"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        connectionSubtitle = connSub
        connTextCol.addView(connTitle)
        connTextCol.addView(connSub)
        conn.addView(connTextCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val connBat = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#5FD38A"))
        }
        connectionBatteryBadge = connBat
        conn.addView(connBat)
        connectionRow = conn

        // 3. Voice Reading Waveform Row
        val voice = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        val wave = CapsuleWaveformView(context)
        waveformView = wave
        voice.gravity = Gravity.CENTER
        voice.addView(modelView(), LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(8) })
        voice.addView(wave, LinearLayout.LayoutParams(dp(44), dp(24)))
        voiceRow = voice

        pill.addView(compact, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        pill.addView(conn, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        pill.addView(voice, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        root.addView(pill, FrameLayout.LayoutParams(
            dp(DynamicCapsuleController.config.value.pillWidthDp),
            dp(34)
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
        })
        return root
    }

    private fun createLayoutParams(config: CapsuleConfig): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = dp(config.offsetXdp)
            y = dp(config.offsetYdp)
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun modeDisplayLabel(mode: AmbientSoundMode): String = when (mode) {
        AmbientSoundMode.NOISE_CANCELING -> "降噪模式"
        AmbientSoundMode.AMBIENT_SOUND -> "环境声模式"
        AmbientSoundMode.OFF -> "环境声关闭"
    }

    private fun cleanupViews() {
        rootFrame = null
        pillContainer = null
        pillBackground = null
        windowParams = null
        compactRow = null
        compactModeBadge = null
        compactBatteryText = null
        connectionRow = null
        connectionTitle = null
        connectionSubtitle = null
        connectionBatteryBadge = null
        voiceRow = null
        waveformView = null
        currentWidthPx = 0
        currentHeightPx = 0
    }

    private fun dp(value: Int): Int = dpF(value.toFloat()).roundToInt()

    private fun dpF(value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        )
    }
}
