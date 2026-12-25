package com.xm5.connect

import android.graphics.Color
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.xm5.connect.ui.Xm5ConnectApp
import com.xm5.connect.ui.Xm5ViewModel
import com.xm5.connect.voice.Xm5NotificationListenerService
import com.xm5.connect.ui.theme.Xm5ConnectTheme

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: Xm5ViewModel

    override fun onStart() {
        super.onStart()
        viewModel.openSession(true)
        Xm5NotificationListenerService.restoreIfGranted(this)
        lifecycleScope.launch {
            delay(2000L)
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                Xm5NotificationListenerService.refreshStaleBinding(this@MainActivity)
            }
        }
    }

    override fun onDestroy() {
        // Without Bluetooth permission no connected-device service can own the session.
        if (isFinishing && !canConnect()) ControlSession.exit(this)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel = ControlSession.open(application, true)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(0xFF101013.toInt())
        )
        val appearance = com.xm5.connect.ui.theme.Xm5Colors
        appearance.restore(this)
        viewModel.setColorway(appearance.finish)
        setContent {
            Xm5ConnectTheme {
                Xm5ConnectApp(viewModel = viewModel)
            }
        }
    }
}
