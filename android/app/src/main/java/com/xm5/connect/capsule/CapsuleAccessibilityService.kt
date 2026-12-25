package com.xm5.connect.capsule

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * Optional opt-in AccessibilityService used EXCLUSIVELY to elevate the Dynamic Capsule window
 * to `TYPE_ACCESSIBILITY_OVERLAY` on devices (such as realme UI) where a standard
 * `TYPE_APPLICATION_OVERLAY` window sits underneath the status bar punch-hole cutout.
 *
 * Privacy guarantee:
 * - `canRetrieveWindowContent="false"` in `res/xml/capsule_accessibility_config.xml`.
 * - [onAccessibilityEvent] is an intentional no-op and NEVER inspects or reads screen content.
 */
class CapsuleAccessibilityService : AccessibilityService() {

    private var renderer: DynamicCapsuleOverlayRenderer? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        DynamicCapsuleController.onAccessibilityServiceConnected(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally no-op: this service never reads window/screen content.
    }

    override fun onInterrupt() {
        // Intentionally no-op.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        hideOverlay()
        DynamicCapsuleController.onAccessibilityServiceDisconnected()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        hideOverlay()
        DynamicCapsuleController.onAccessibilityServiceDisconnected()
        super.onDestroy()
    }

    internal fun showOverlay() {
        if (renderer == null) {
            renderer = DynamicCapsuleOverlayRenderer(
                context = this,
                windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            )
        }
        val attached = renderer?.attach() == true
        DynamicCapsuleController.setOverlayRunning(attached)
    }

    internal fun hideOverlay() {
        renderer?.detach()
        renderer = null
        DynamicCapsuleController.setOverlayRunning(false)
    }
}
