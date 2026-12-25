package com.xm5.connect.rules

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.sqrt

/**
 * Purely local activity detector using Android [SensorManager] (`TYPE_STEP_DETECTOR` and
 * `TYPE_ACCELEROMETER` variance heuristic). Safe when hardware sensors are unavailable and
 * supports instant manual override via [setManualOverride].
 */
class AdaptiveActivityDetector(
    context: Context?
) {
    private val sensorManager: SensorManager? = runCatching {
        context?.applicationContext?.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    }.getOrNull()

    private val stepSensor: Sensor? = runCatching {
        sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    }.getOrNull()

    private val accelSensor: Sensor? = runCatching {
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    }.getOrNull()

    val hasHardwareSensors: Boolean
        get() = stepSensor != null || accelSensor != null

    private val _currentActivity = MutableStateFlow(UserActivityState.STILL)
    val currentActivity: StateFlow<UserActivityState> = _currentActivity.asStateFlow()

    private val _isManualOverride = MutableStateFlow(false)
    val isManualOverride: StateFlow<Boolean> = _isManualOverride.asStateFlow()

    @Volatile
    private var lastSensorActivity: UserActivityState = UserActivityState.STILL

    @Volatile
    private var isStarted: Boolean = false

    private val lock = Any()
    private val recentStepTimestamps = ArrayDeque<Long>()
    private val recentAccelMagnitudes = ArrayDeque<Double>()
    private var lastEvaluationMs: Long = 0L

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val nowMs = System.currentTimeMillis()
            val classified: UserActivityState? = synchronized(lock) {
                when (event.sensor.type) {
                    Sensor.TYPE_STEP_DETECTOR -> {
                        recentStepTimestamps.addLast(nowMs)
                        pruneOldStepsLocked(nowMs)
                    }

                    Sensor.TYPE_ACCELEROMETER -> {
                        if (event.values.size >= 3) {
                            val x = event.values[0].toDouble()
                            val y = event.values[1].toDouble()
                            val z = event.values[2].toDouble()
                            val mag = sqrt(x * x + y * y + z * z)
                            recentAccelMagnitudes.addLast(mag)
                            while (recentAccelMagnitudes.size > ACCEL_WINDOW_SIZE) {
                                recentAccelMagnitudes.removeFirst()
                            }
                        }
                    }
                }

                if (nowMs - lastEvaluationMs < EVAL_INTERVAL_MS && recentAccelMagnitudes.size < ACCEL_WINDOW_SIZE) {
                    null
                } else {
                    lastEvaluationMs = nowMs
                    pruneOldStepsLocked(nowMs)
                    val variance = computeVariance(recentAccelMagnitudes)
                    classifyFromMetrics(
                        stepsInWindow = recentStepTimestamps.size,
                        accelVariance = variance
                    )
                }
            }

            if (classified != null) {
                onSensorActivityDetected(classified)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /**
     * Starts listening to available motion sensors. Safe no-op if sensors are unavailable.
     */
    fun start() {
        if (isStarted) return
        val sm = sensorManager ?: return
        isStarted = true
        runCatching {
            stepSensor?.let { sm.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_NORMAL) }
            accelSensor?.let { sm.registerListener(sensorListener, it, SensorManager.SENSOR_DELAY_NORMAL) }
        }
    }

    /**
     * Stops sensor listeners to save battery.
     */
    fun stop() {
        if (!isStarted) return
        isStarted = false
        runCatching {
            sensorManager?.unregisterListener(sensorListener)
        }
    }

    /**
     * Sets or clears a manual activity override for instant testing or user preference.
     * Passing `null` resumes automatic sensor classification.
     */
    fun setManualOverride(activity: UserActivityState?) {
        if (activity != null) {
            _isManualOverride.value = true
            _currentActivity.value = activity
        } else {
            _isManualOverride.value = false
            _currentActivity.value = lastSensorActivity
        }
    }

    /**
     * Feeds a sensor-classified activity sample (ignored for [currentActivity] while manual override is active).
     */
    fun onSensorActivityDetected(activity: UserActivityState) {
        lastSensorActivity = activity
        if (!_isManualOverride.value) {
            _currentActivity.value = activity
        }
    }

    private fun pruneOldStepsLocked(nowMs: Long) {
        val cutoff = nowMs - STEP_WINDOW_MS
        while (recentStepTimestamps.isNotEmpty() && recentStepTimestamps.first() < cutoff) {
            recentStepTimestamps.removeFirst()
        }
    }

    companion object {
        private const val STEP_WINDOW_MS = 6_000L
        private const val EVAL_INTERVAL_MS = 1_500L
        private const val ACCEL_WINDOW_SIZE = 20

        /**
         * Pure heuristic mapping step count (in a 6-second window) and accelerometer magnitude
         * variance (m^2/s^4) to a [UserActivityState].
         */
        fun classifyFromMetrics(stepsInWindow: Int, accelVariance: Double): UserActivityState {
            return when {
                stepsInWindow >= 12 || accelVariance >= 6.0 -> UserActivityState.RUNNING
                stepsInWindow >= 3 || accelVariance >= 1.2 -> UserActivityState.WALKING
                accelVariance >= 0.18 -> UserActivityState.IN_VEHICLE
                else -> UserActivityState.STILL
            }
        }

        internal fun computeVariance(samples: Collection<Double>): Double {
            if (samples.size < 2) return 0.0
            val mean = samples.sum() / samples.size
            var sumSq = 0.0
            for (v in samples) {
                val diff = v - mean
                sumSq += diff * diff
            }
            return sumSq / samples.size
        }
    }
}
