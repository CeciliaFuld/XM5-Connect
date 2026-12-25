package com.xm5.connect.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.components.StatusPill
import com.xm5.connect.ui.components.SubScreenTopBar
import com.xm5.connect.ui.theme.Xm5Colors

private data class GuideCardSpec(
    val title: String,
    val badgeText: String,
    val description: String,
    val gestureTips: List<String>,
    val icon: ImageVector,
    val actionLabel: String? = null,
    val targetGroup: SettingsGroupId? = null
)

@Composable
fun Xm5GuideScreen(
    onBack: () -> Unit,
    onJumpToSettingsGroup: (SettingsGroupId) -> Unit
) {
    val guideCards = listOf(
        GuideCardSpec(
            title = "触摸式传感器控制面板的可用操作",
            badgeText = "右耳罩手势",
            description = "轻触或滑动右侧耳罩外面板，即可在无需拿出手机的情况下完成常用媒体控制。",
            gestureTips = listOf(
                "轻点两下：播放 / 暂停音乐，或接听 / 挂断通话",
                "向前 / 向后滑动：下一曲 / 上一曲（滑动并按住可快进/快退）",
                "向上 / 向下滑动：调高 / 调低音量"
            ),
            icon = Icons.Rounded.TouchApp,
            actionLabel = "前往「控制」设置",
            targetGroup = SettingsGroupId.CONTROLS
        ),
        GuideCardSpec(
            title = "快速听到环境声音：“快速注意模式”",
            badgeText = "硬件内置功能",
            description = "当需要临时听清车站广播或他人对话时，使用右手掌完全盖住右侧耳罩即可立即压低音乐音量并收入外部声音。",
            gestureTips = listOf(
                "右手捂住整个右耳罩：立即进入快速注意模式",
                "松开手掌：自动恢复之前的降噪与播放音量"
            ),
            icon = Icons.Rounded.PanTool
        ),
        GuideCardSpec(
            title = "NC/AMB 按钮的可用操作",
            badgeText = "左耳罩物理键",
            description = "单击左侧耳罩下方的 NC/AMB 实体按键，可按配置顺序循环切换降噪、环境声音与关闭状态。",
            gestureTips = listOf(
                "单击：在「降噪 / 环境声音 / 关闭」间循环切换",
                "可在「控制」设置中精简循环项或改为语音助手键"
            ),
            icon = Icons.Rounded.RadioButtonChecked,
            actionLabel = "配置 NC/AMB 按钮",
            targetGroup = SettingsGroupId.CONTROLS
        ),
        GuideCardSpec(
            title = "定制 Quick Access 功能",
            badgeText = "双击 / 三击快捷启动",
            description = "通过双击或三击左耳罩 NC/AMB 键，无需解锁手机即可快速启动预设音乐服务或后续阶段的自定义本地指令。",
            gestureTips = listOf(
                "双击 NC/AMB 键：触发 Quick Access 槽位 1",
                "三击 NC/AMB 键：触发 Quick Access 槽位 2"
            ),
            icon = Icons.Rounded.Bolt,
            actionLabel = "前往 Quick Access 设置",
            targetGroup = SettingsGroupId.QUICK_ACCESS
        ),
        GuideCardSpec(
            title = "戴着耳机与他人通话：“智能免摘”",
            badgeText = "语音自动检测",
            description = "开启智能免摘后，只要您开口说话，WH-1000XM5 会自动暂停当前播放内容并收入外部环境声音，对话结束后自动恢复。",
            gestureTips = listOf(
                "支持调节语音检测灵敏度（自动 / 高 / 低）",
                "可自定义对话结束后的自动恢复时长（5 秒 / 15 秒 / 30 秒 / 手动）"
            ),
            icon = Icons.Rounded.RecordVoiceOver,
            actionLabel = "前往「智能免摘」设置",
            targetGroup = SettingsGroupId.AMBIENT_SOUND
        ),
        GuideCardSpec(
            title = "自动优化降噪性能：“自动 NC 优化”",
            badgeText = "硬件实时自适应",
            description = "WH-1000XM5 内置气压与佩戴状态传感器，会持续根据佩戴贴合度、眼镜、头发及环境气压自动优化主动降噪表现，无需手动校准。",
            gestureTips = listOf(
                "全程在耳机内部 DSP 芯片实时运行，自动保持最佳降噪效果",
                "开启降噪模式后即自动生效"
            ),
            icon = Icons.Rounded.AutoAwesome
        )
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Xm5Colors.Background)
    ) {
        SubScreenTopBar(
            title = "WH-1000XM5 指南",
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "guide_intro") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Xm5Colors.SonyBlueSoft,
                    border = BorderStroke(1.dp, Xm5Colors.SonyBlue.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Hearing,
                            contentDescription = null,
                            tint = Xm5Colors.SonyBlue
                        )
                        Text(
                            text = "快速掌握 WH-1000XM5 触控手势、物理按键与降噪特性，并可一键直达对应配置页。",
                            style = MaterialTheme.typography.bodySmall,
                            color = Xm5Colors.TextPrimary
                        )
                    }
                }
            }

            itemsIndexed(guideCards, key = { idx, _ -> "guide_$idx" }) { idx, card ->
                SoundConnectCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Xm5Colors.SonyBlueSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = card.icon,
                                contentDescription = null,
                                tint = Xm5Colors.SonyBlue,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "${idx + 1}.",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Xm5Colors.SonyBlue,
                                    fontWeight = FontWeight.Bold
                                )
                                StatusPill(text = card.badgeText, accentColor = Xm5Colors.SonyBlue)
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = card.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = Xm5Colors.TextPrimary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = card.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Xm5Colors.TextSecondary
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Xm5Colors.Background,
                        border = BorderStroke(1.dp, Xm5Colors.Divider)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            card.gestureTips.forEach { tip ->
                                Text(
                                    text = "• $tip",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Xm5Colors.TextPrimary
                                )
                            }
                        }
                    }

                    if (card.actionLabel != null && card.targetGroup != null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = { onJumpToSettingsGroup(card.targetGroup) },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Xm5Colors.SonyBlueSoft,
                                contentColor = Xm5Colors.SonyBlue
                            ),
                            border = BorderStroke(1.dp, Xm5Colors.SonyBlue.copy(alpha = 0.45f))
                        ) {
                            Text(card.actionLabel, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
