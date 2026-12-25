package com.xm5.connect.capsule

import com.xm5.connect.sessionStopped

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.xm5.connect.model.AmbientSoundMode

/**
 * Handles interactive quick-action taps (`降噪`, `环境声`, `关闭`, `跳过播报`, `切换播报`)
 * directly from the native Android 16 Live Updates / realme GT6 Fluid Cloud notification card.
 */
class CapsuleActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (context.sessionStopped()) return
        val action = intent?.action ?: return
        DynamicCapsuleController.init(context.applicationContext)

        if (!DynamicCapsuleController.config.value.enabled) return
        when (action) {
            ACTION_CYCLE_MODE -> DynamicCapsuleController.cycleMode()
            ACTION_CYCLE_EQ -> DynamicCapsuleController.cycleEq()
            ACTION_SET_NC -> DynamicCapsuleController.dispatchModeChange(AmbientSoundMode.NOISE_CANCELING)
            ACTION_SET_AMB -> DynamicCapsuleController.dispatchModeChange(AmbientSoundMode.AMBIENT_SOUND)
            ACTION_SET_OFF -> DynamicCapsuleController.dispatchModeChange(AmbientSoundMode.OFF)
            ACTION_SKIP_VOICE -> DynamicCapsuleController.dispatchSkipVoice()
            ACTION_TOGGLE_VOICE -> DynamicCapsuleController.dispatchToggleVoice()
        }
    }

    companion object {
        const val ACTION_CYCLE_MODE = "com.xm5.connect.capsule.CYCLE_MODE"
        const val ACTION_CYCLE_EQ = "com.xm5.connect.capsule.CYCLE_EQ"
        const val ACTION_SET_NC = "com.xm5.connect.capsule.ACTION_SET_NC"
        const val ACTION_SET_AMB = "com.xm5.connect.capsule.ACTION_SET_AMB"
        const val ACTION_SET_OFF = "com.xm5.connect.capsule.ACTION_SET_OFF"
        const val ACTION_SKIP_VOICE = "com.xm5.connect.capsule.ACTION_SKIP_VOICE"
        const val ACTION_TOGGLE_VOICE = "com.xm5.connect.capsule.ACTION_TOGGLE_VOICE"
    }
}
