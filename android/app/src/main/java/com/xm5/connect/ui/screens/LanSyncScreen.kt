package com.xm5.connect.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.xm5.connect.sync.ControlHolder
import com.xm5.connect.sync.LanSyncState
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.components.SubScreenTopBar
import com.xm5.connect.ui.theme.Xm5Colors

@Composable
fun LanSyncScreen(
    syncState: LanSyncState,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onHandoffControl: (ControlHolder) -> Unit,
    onConfirm: (Boolean) -> Unit,
    onForget: () -> Unit,
    onScan: (String) -> Unit,
    onBack: () -> Unit
) {
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let(onScan)
    }
    val running = syncState.isRunning
    val linked = syncState.connectedClients > 0
    Column(Modifier.fillMaxSize().background(Xm5Colors.Background)) {
        SubScreenTopBar(title = "电脑协同", onBack = onBack)
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                SoundConnectCard {
                    Text(if (linked) "已连接 Windows" else if (running) "等待电脑连接" else "协同已关闭",
                        color = Xm5Colors.TextPrimary, style = MaterialTheme.typography.titleLarge)
                    Text(syncState.lastSyncMessage, color = Xm5Colors.TextSecondary)
                    if (running) Text(syncState.localIpAddress, color = Xm5Colors.TextPrimary)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = if (running) onStopServer else onStartServer) {
                            Text(if (running) "停止协同" else "开启协同")
                        }
                        if (running && !linked) Button(onClick = {
                            scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setBeepEnabled(false).setPrompt("扫描 Windows 端配对二维码"))
                        }) { Text("扫码配对") }
                    }
                }
            }
            syncState.pairingCode?.let { code ->
                item {
                    SoundConnectCard {
                        Text("确认电脑上显示相同的配对码", color = Xm5Colors.TextPrimary)
                        Text(code, color = Xm5Colors.TextPrimary, style = MaterialTheme.typography.headlineMedium)
                        Row {
                            Button(onClick = { onConfirm(true) }) { Text("一致，允许配对") }
                            TextButton(onClick = { onConfirm(false) }) { Text("拒绝") }
                        }
                    }
                }
            }
            if (linked || syncState.controlHolder == ControlHolder.PC) item {
                SoundConnectCard {
                    Text(when {
                        syncState.moving -> "正在核对耳机连接"
                        !linked && syncState.controlHolder == ControlHolder.PC ->
                            "上次由电脑直连，等待恢复协同。需要单独使用时可点手机接管。"
                        !syncState.active -> "尚未确认耳机设置连接"
                        syncState.controlHolder == ControlHolder.PHONE -> "手机直连耳机"
                        else -> "电脑直连耳机"
                    }, color = Xm5Colors.TextPrimary)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(enabled = !syncState.moving, onClick = { onHandoffControl(ControlHolder.PHONE) }) { Text("手机接管") }
                        OutlinedButton(enabled = linked && !syncState.moving, onClick = { onHandoffControl(ControlHolder.PC) }) { Text("电脑接管") }
                    }
                }
            }
            if (running && syncState.paired) item {
                OutlinedButton(onClick = onForget) { Text("解除电脑配对") }
            }
        }
    }
}
