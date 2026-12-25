package com.xm5.connect.ui.components

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.os.PowerManager
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.xm5.connect.model.*
import com.xm5.connect.ui.theme.Xm5Colors
import io.github.sceneview.SceneView
import io.github.sceneview.utils.worldToScreen
import io.github.sceneview.math.Position
import io.github.sceneview.math.Rotation
import io.github.sceneview.math.Scale
import io.github.sceneview.node.ModelNode
import io.github.sceneview.node.Node
import org.json.JSONObject
import kotlin.math.*

// The mobile viewport is wider than it is tall. Offset the close-ups in
// the camera's horizontal plane to keep both earcups centred as we dolly in.
enum class Shot(
    val x: Float, val y: Float, val z: Float,
    val az: Float, val el: Float, val distance: Float
) {
    HERO(0f, 0f, 0f, .60f, .15f, 4f),
    NC(.22f, .015f, 0f, 1.20f, .12f, 3.57f),
    EQ(.10f, -.38f, -.215f, -.95f, .12f, 2.4f),
    BATTERY(.095f, -.45f, .045f, .35f, -.95f, 2.2f)
}

private data class CameraPose(
    val x: Float, val y: Float, val z: Float,
    val azimuth: Float, val elevation: Float, val distance: Float
) {
    fun interpolate(to: CameraPose, t: Float): CameraPose {
        fun mix(a: Float, b: Float) = a + (b - a) * t
        return CameraPose(
            mix(x, to.x), mix(y, to.y), mix(z, to.z),
            mix(azimuth, to.azimuth), mix(elevation, to.elevation), mix(distance, to.distance)
        )
    }
}

private fun Shot.pose() = CameraPose(x, y, z, az, el, distance)

private const val CAMERA_DURATION_NS = 760_000_000L
private const val IDLE_FRAME_NS = 30_000_000L

internal class HeadsetView(context: Context, val onSlow: () -> Unit, val overlay: (List<Offset>, Float) -> Unit) :
    SceneView(context, isOpaque = false, cameraManipulator = null) {
    private val pivot = Node(engine)
    private val model = ModelNode(modelLoader.createModelInstance("wh1000xm5.glb"), autoAnimate = false)
    private val rings = ModelNode(modelLoader.createModelInstance("nc-ring.glb"), autoAnimate = false)
    private val finishes = context.assets.open("colorways.json").bufferedReader().use {
        JSONObject(it.readText()).getJSONObject("colorways")
    }
    private var finish: HeadphoneColorway? = null
    private var mode = AmbientSoundMode.OFF
    private var connected = false
    private var shot = Shot.HERO
    private var slowFrames = 0
    private var frames = 8
    private var lastFrame = 0L
    private var touched = SystemClock.uptimeMillis()
    private var dragging = false
    private var yaw = 0f
    private var pitch = 0f
    private var spin = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var currentPose = shot.pose()
    private var startPose = currentPose
    private var endPose = currentPose
    private var startSpin = 0f
    private var transitionStart: Long? = null

    init {
        model.rotation = Rotation(0f,90f,0f)
        model.scale = Scale(1.6f / 2.828f)
        model.position = Position(0f,.04f,0f)
        model.parent = pivot
        rings.parent = pivot
        addChildNode(pivot)
    }

    fun update(state: HeadphoneState, target: Shot, online: Boolean) {
        val appearanceChanged = finish != state.colorway || mode != state.ambientSoundMode || connected != online
        if (target != shot || connected && !online) {
            // Retarget from the last presented pose, even if Back interrupts a close-up.
            startPose = currentPose
            endPose = target.pose()
            shot = target
            transitionStart = 0L
            startSpin = if (online) (spin + yaw).let { it - 360f * round(it / 360f) } else 0f
            spin = startSpin
            yaw = 0f
            touched = SystemClock.uptimeMillis()
            frames = 8
        }
        if (!appearanceChanged) return
        finish = state.colorway
        val lightFinish = finish == HeadphoneColorway.PLATINUM_SILVER || finish == HeadphoneColorway.SMOKY_PINK
        mainLightNode?.intensity = if (lightFinish) 38500f else 85000f
        environment.indirectLight?.intensity = if (lightFinish) 12500f else 32000f
        connected = online
        mode = state.ambientSoundMode
        val colorway = finishes.getJSONObject(state.colorway.name)
        rings.isVisible = online && mode == AmbientSoundMode.NOISE_CANCELING
        if (rings.isVisible) {
            val tint = android.graphics.Color.parseColor(colorway.getString("accent"))
            fun linear(shift: Int) = Math.pow(((tint shr shift) and 255) / 255.0, 2.2).toFloat()
            for (material in rings.materialInstances.flatten()) {
                material.setParameter("baseColorFactor", linear(16), linear(8), linear(0), .6f)
            }
        }
        val palette = colorway.getJSONObject("materials")
        for (material in model.materialInstances.flatten()) {
            val name = material.name
            // Retain the GLB's original ink and alpha on light finishes.
            if (name == "Material.007") {
                val ink = if (online && !lightFinish) .92f else .528172f
                material.setParameter("baseColorFactor", ink, ink, ink, 1f)
                continue
            }
            val factors = palette.optJSONArray(name) ?: continue
            val rgb = FloatArray(3) { factors.getDouble(it).toFloat() }
            val gray = rgb.average().toFloat()
            val dim = if (mode == AmbientSoundMode.NOISE_CANCELING && name.contains("plastic", true)) .92f else 1f
            fun channel(i: Int) = if (online) rgb[i]*dim else gray*.85f + rgb[i]*.15f
            material.setParameter("baseColorFactor",channel(0),channel(1),channel(2),1f)
        }
        touched = SystemClock.uptimeMillis()
        frames = 8
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!connected) return false
        touched = SystemClock.uptimeMillis()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                yaw += (event.x-lastX)*180f/width
                pitch = (pitch+(event.y-lastY)*100f/height).coerceIn(-29f,29f)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
            }
        }
        lastX = event.x
        lastY = event.y
        return true
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) frames = 8
    }

    override fun onResized(width: Int, height: Int) {
        super.onResized(width,height)
        frames = 8
    }

    override fun onFrame(frameTimeNanos: Long) {
        if (!isShown || windowVisibility != View.VISIBLE || !uiHelper.isReadyToRender) return
        // A bottom sheet can keep window focus after the system settings activity
        // returns. Refill a recreated surface before pausing the animation.
        if (!hasWindowFocus() && frames <= 0) return
        val now = SystemClock.uptimeMillis()
        val movingCamera = transitionStart != null
        val rotating = shot == Shot.HERO && connected && !dragging && now - touched < 10_000
        val ripple = connected && mode == AmbientSoundMode.AMBIENT_SOUND
        val interactive = movingCamera || dragging || abs(yaw) + abs(pitch) >= .02f
        val elapsed = frameTimeNanos - lastFrame
        // Let Choreographer pace gestures and camera moves. Only idle effects run at 30 fps.
        if (!interactive && (elapsed < IDLE_FRAME_NS || (frames <= 0 && !rotating && !ripple))) return
        if (!getGlobalVisibleRect(visibleRect)) return
        slowFrames = if (elapsed in 100_000_000L..500_000_000L) slowFrames + 1 else 0
        if (slowFrames >= 20) {
            post { onSlow() }
            return
        }
        lastFrame = frameTimeNanos
        val dt = min(elapsed / 1e9f, .06f)
        if (movingCamera) {
            if (transitionStart == 0L) transitionStart = frameTimeNanos
            val progress = ((frameTimeNanos - checkNotNull(transitionStart)).toFloat() / CAMERA_DURATION_NS)
                .coerceIn(0f, 1f)
            val eased = progress * progress * (3f - 2f * progress)
            currentPose = startPose.interpolate(endPose, eased)
            spin = startSpin * (1f - eased)
            if (progress >= 1f) transitionStart = null
        } else if (rotating) {
            spin += dt * 8.6f
        }
        if (!dragging) {
            val decay = exp(-9f * dt)
            yaw *= decay
            pitch *= decay
        }
        pivot.rotation = Rotation(pitch, spin + yaw, 0f)
        if (movingCamera || frames > 0) {
            val pose = currentPose
            val target = Position(pose.x, pose.y, pose.z)
            val radius = pose.distance * cos(pose.elevation)
            cameraNode.position = Position(
                target.x + radius * sin(pose.azimuth),
                target.y + pose.distance * sin(pose.elevation),
                target.z + radius * cos(pose.azimuth)
            )
            cameraNode.lookAt(target)
            if (frames > 0) cameraNode.setProjection(32.0)
            val fromBelow = (-pose.elevation / .95f).coerceIn(0f, 1f)
            mainLightNode?.lightDirection = Position(-.45f, -.8f + 1.6f * fromBelow, -.55f)
        }
        super.onFrame(frameTimeNanos)
        if (frames > 0) frames--
        if (ripple) {
            val points = listOf(-1f,1f).map { side ->
                val local = Position(side*.69f,-.136f,.114f)
                val p = pivot.getWorldPosition(local)
                val pixel = view.worldToScreen(p)
                Offset(pixel.x,pixel.y)
            }
            overlay(points, (now%2200L)/2200f)
        }
    }

    private val visibleRect = android.graphics.Rect()
}

@Composable
fun HeadsetStage(state: HeadphoneState, shot: Shot, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val online = state.operationMode == OperationMode.DEMO || state.connectionState == ConnectionState.CONNECTED
    val accent = Xm5Colors.SonyBlue
    var failed by remember { mutableStateOf(false) }
    var points by remember { mutableStateOf(emptyList<Offset>()) }
    var phase by remember { mutableFloatStateOf(0f) }
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var saving by remember { mutableStateOf(power.isPowerSaveMode) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                saving = power.isPowerSaveMode
            }
        }
        context.registerReceiver(receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        onDispose { context.unregisterReceiver(receiver) }
    }
    val static = !Xm5Colors.live || saving || failed
    Box(modifier.background(Brush.radialGradient(listOf(accent.copy(.12f), Color.Transparent)))) {
        if (!static) {
            AndroidView(factory = { ctx ->
                runCatching<View> {
                    HeadsetView(ctx, onSlow = { failed = true }) { centers, progress -> points = centers; phase = progress }
                }.getOrElse {
                    android.util.Log.e("XM5Stage","Using static model",it)
                    failed = true
                    View(ctx)
                }
            }, modifier = Modifier.fillMaxSize(), update = {
                it.alpha = if (online) 1f else .45f
                (it as? HeadsetView)?.update(state,shot,online)
            })
            if (online && state.ambientSoundMode == AmbientSoundMode.AMBIENT_SOUND) {
                Canvas(Modifier.fillMaxSize()) {
                    for (pt in points) {
                        for (i in 0..2) {
                            val f = (phase+i/3f)%1f
                            drawCircle(accent.copy((1-f)*.65f), (4+f*28).dp.toPx(),pt,style=Stroke(1.4.dp.toPx()))
                        }
                    }
                }
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                0f to Xm5Colors.Background,
                .09f to Color.Transparent, .87f to Color.Transparent, 1f to Xm5Colors.Background)))
        } else {
            val snapshot = remember(state.colorway) {
                context.assets.open(state.colorway.name+".webp").use { BitmapFactory.decodeStream(it).asImageBitmap() }
            }
            val grayscale = remember {
                androidx.compose.ui.graphics.ColorFilter.colorMatrix(
                    androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0f) })
            }
            Image(snapshot, "WH-1000XM5", Modifier.fillMaxSize(),
                alpha = if (online) 1f else .45f, colorFilter = if (online) null else grayscale)
        }
    }
}
