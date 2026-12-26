package com.xm5.connect.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.xm5.connect.model.*
import com.xm5.connect.ui.model.labelText
import com.xm5.connect.ui.theme.Xm5Colors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val HeadphoneState.linkCodec: AudioCodec
    get() = when {
        operationMode == OperationMode.DEMO -> codec
        phoneCodec != AudioCodec.UNKNOWN -> phoneCodec
        else -> AudioCodec.UNKNOWN
    }

internal val HeadphoneState.linkLabel: String
    get() = when {
        operationMode == OperationMode.DEMO -> codec.labelText()
        !phoneConnected -> "手机音频未连"
        linkCodec != AudioCodec.UNKNOWN -> "手机 " + linkCodec.labelText()
        lastPhoneCodec != AudioCodec.UNKNOWN -> "上次 " + lastPhoneCodec.labelText()
        else -> "查看编码"
    }

@Composable
internal fun LdacRow(state: HeadphoneState, open: () -> Unit) {
    val active = state.linkCodec == AudioCodec.LDAC
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open)
        .heightIn(min = 44.dp).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("LDAC 高清音频", Modifier.weight(1f), fontSize = 14.sp)
        Text(if (active) "已启用" else state.linkLabel, fontSize = 13.sp, color = Xm5Colors.SonyBlue)
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = Xm5Colors.TextMuted)
    }
}

@Composable
internal fun BluetoothSettingsButton() {
    val context = LocalContext.current
    var settingsUnavailable by remember { mutableStateOf(false) }
    OutlinedButton(onClick = {
        try {
            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            settingsUnavailable = true
        } catch (_: SecurityException) {
            settingsUnavailable = true
        }
    }, modifier = Modifier.fillMaxWidth()) { Text("打开手机蓝牙设置") }
    if (settingsUnavailable) StudioNote("请从系统设置手动打开蓝牙页面。")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LdacSheet(
    state: HeadphoneState,
    setQuality: (ConnectionQualityMode) -> Unit,
    query: () -> Unit,
    selectSource: (String) -> Unit,
    dismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val demo = state.operationMode == OperationMode.DEMO
    val connected = state.connectionState == ConnectionState.CONNECTED || demo
    val quality = state.connectionQualityMode == ConnectionQualityMode.SOUND_QUALITY
    val active = state.linkCodec == AudioCodec.LDAC
    val phoneTarget = state.phoneSourceMac?.takeIf {
        !demo && !state.phoneIsSource && state.received(0x3602) && state.received(0x3601) &&
            state.playbackLockedMac == null && state.connectedDevices.count { d -> d.isConnected } == 2
    }
    var checking by remember { mutableStateOf(false) }

    // Phone-side codec negotiation is separate from the XM5 sound quality preference.
    // Only the headset's report determines the active codec, including after Settings.
    LifecycleResumeEffect(connected, demo) {
        val job = scope.launch {
            if (connected && !demo) {
                delay(500)
                query()
            }
        }
        onPauseOrDispose { job.cancel() }
    }

    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(true),
        containerColor = Xm5Colors.CardSurface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 22.dp, end = 22.dp, bottom = 22.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("LDAC 高清音频", Modifier.weight(1f), fontSize = 19.sp)
                Text(when {
                    !connected -> "未连接"
                    demo -> "模拟模式"
                    active -> "已启用"
                    else -> "蓝牙音频"
                }, color = Xm5Colors.SonyBlue, fontSize = 13.sp)
            }
            Spacer(Modifier.height(14.dp))
            if (connected && !demo) {
                val phone = when {
                    !state.phoneConnected -> "未连接"
                    state.linkCodec == AudioCodec.UNKNOWN -> "待确认"
                    else -> state.linkCodec.labelText()
                }
                val input = if (state.phoneIsSource) "本机" else
                    state.connectedDevices.firstOrNull { it.isPlayingAudio }?.name
                if (state.phoneConnected && state.linkCodec == AudioCodec.UNKNOWN && state.lastPhoneCodec != AudioCodec.UNKNOWN) {
                    CodecLine("手机上次确认", state.lastPhoneCodec.labelText())
                } else {
                    CodecLine("手机连接", phone)
                }
                CodecLine(input?.let { "耳机音源 · $it" } ?: "耳机报告", state.codec.labelText())
                Spacer(Modifier.height(10.dp))
            }
            when {
                !connected -> StudioNote("请先连接耳机")
                demo -> StudioNote("切换到真机蓝牙后可检查实际编码。")
                !state.phoneConnected -> StudioNote("耳机控制已连接。要用手机播放，请在手机蓝牙设置中连接 WH-1000XM5。")
                active && state.codec != AudioCodec.LDAC ->
                    StudioNote("手机已协商 LDAC。双设备连接时，耳机可能报告另一个音源的编码。")
                active -> Unit
                phoneTarget != null && state.linkCodec == AudioCodec.UNKNOWN ->
                    StudioNote("当前音源是另一台设备。切到手机会中断该设备的声音。")
                state.linkCodec == AudioCodec.UNKNOWN ->
                    StudioNote("请用手机播放音乐再检查。耳机当前报告的是所选音源的编码。")
                !quality -> StudioNote("先将耳机切换为「声音质量优先」，再到手机蓝牙设置开启 LDAC。")
                else -> StudioNote("可在手机蓝牙设置中查看高清音频开关。切换后播放音乐，再检查实际编码。")
            }
            if (connected && !demo) {
                Spacer(Modifier.height(18.dp))
                if (phoneTarget != null && state.linkCodec == AudioCodec.UNKNOWN) {
                    Button(enabled = !checking, onClick = {
                        checking = true
                        selectSource(phoneTarget)
                        scope.launch {
                            delay(1500)
                            query()
                            checking = false
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("切到手机并检查") }
                }
                if (state.phoneConnected && state.received(0xE600) && !quality && !active) {
                    Button(onClick = { setQuality(ConnectionQualityMode.SOUND_QUALITY) },
                        modifier = Modifier.fillMaxWidth()) { Text("切换至声音质量优先") }
                } else {
                    BluetoothSettingsButton()
                }
                TextButton(enabled = !checking, onClick = {
                    scope.launch {
                        checking = true
                        query()
                        delay(1200)
                        checking = false
                    }
                }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text(if (checking) "正在检查…" else "重新检查编码")
                }
            }
        }
    }
}

@Composable
private fun CodecLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 8.dp), fontSize = 14.sp, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Text(value, color = Xm5Colors.SonyBlue, fontSize = 14.sp)
    }
}
