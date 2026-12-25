package com.xm5.connect.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xm5.connect.ui.theme.Xm5Colors

@Composable
fun SoundConnectCard(
    modifier: Modifier = Modifier,
    containerColor: Color = Xm5Colors.CardSurface,
    borderColor: Color = Xm5Colors.CardBorder,
    onClick: (() -> Unit)? = null,
    contentPadding: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier
                        .clip(shape)
                        .clickable(onClick = onClick)
                } else {
                    Modifier
                }
            ),
        shape = shape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content
        )
    }
}

@Composable
fun CardHeaderRow(
    title: String,
    subtitle: String? = null,
    onDetailClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = Xm5Colors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Xm5Colors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (trailing != null) {
            trailing()
        } else if (onDetailClick != null) {
            IconButton(
                onClick = onDetailClick,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "查看详情",
                    tint = Xm5Colors.TextSecondary
                )
            }
        }
    }
}

@Composable
fun SoundConnectSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    val travel by animateDpAsState(if (checked) 18.dp else 0.dp, label = "switch")
    Box(Modifier.size(48.dp).alpha(if (enabled) 1f else .45f)
        .clip(CircleShape).toggleable(value = checked, enabled = enabled,
            role = Role.Switch, onValueChange = onCheckedChange),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(42.dp, 24.dp).background(
            if (checked) Xm5Colors.SonyBlue else Xm5Colors.CardSurfaceElevated, CircleShape)) {
            Box(Modifier.offset(x = 3.dp + travel, y = 3.dp).size(18.dp)
                .background(if (checked) Xm5Colors.Background else Xm5Colors.TextSecondary, CircleShape))
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    accentColor: Color = Xm5Colors.SonyBlue,
    containerColor: Color = accentColor.copy(alpha = 0.16f),
    modifier: Modifier = Modifier,
    leadingDot: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(containerColor)
            .border(1.dp, accentColor.copy(alpha = 0.35f), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (leadingDot) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(accentColor)
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = accentColor,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
fun BatteryBadge(
    level: Int,
    isCharging: Boolean,
    modifier: Modifier = Modifier
) {
    if (level < 0) {
        Text("电量 —", color = Xm5Colors.TextSecondary, modifier = modifier)
        return
    }
    val clamped = level.coerceIn(0, 100)
    val fillColor = when {
        isCharging -> Xm5Colors.HealthyGreen
        clamped <= 20 -> Xm5Colors.DangerRed
        clamped <= 35 -> Xm5Colors.WarningAmber
        else -> Xm5Colors.TextPrimary
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Canvas(modifier = Modifier.size(width = 24.dp, height = 13.dp)) {
            val bodyWidth = size.width - 3.dp.toPx()
            val bodyHeight = size.height
            drawRoundRect(
                color = Xm5Colors.TextSecondary,
                topLeft = Offset.Zero,
                size = Size(bodyWidth, bodyHeight),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                style = Stroke(width = 1.3.dp.toPx())
            )
            // Battery positive terminal
            drawRoundRect(
                color = Xm5Colors.TextSecondary,
                topLeft = Offset(bodyWidth + 1.dp.toPx(), bodyHeight * 0.28f),
                size = Size(2.dp.toPx(), bodyHeight * 0.44f),
                cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx())
            )
            val innerPad = 2.2.dp.toPx()
            val fillWidth = ((bodyWidth - innerPad * 2) * (clamped / 100f)).coerceAtLeast(0f)
            if (fillWidth > 0f) {
                drawRoundRect(
                    color = fillColor,
                    topLeft = Offset(innerPad, innerPad),
                    size = Size(fillWidth, bodyHeight - innerPad * 2),
                    cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx())
                )
            }
        }
        if (isCharging) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = "正在充电",
                tint = Xm5Colors.HealthyGreen,
                modifier = Modifier.size(15.dp)
            )
        }
        Text(
            text = "$clamped%",
            style = MaterialTheme.typography.labelLarge,
            color = Xm5Colors.TextPrimary,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
fun CodecBadge(
    codecText: String,
    modifier: Modifier = Modifier
) {
    val isHighRes = codecText.equals("LDAC", ignoreCase = true)
    val borderColor = if (isHighRes) Xm5Colors.WarningAmber.copy(alpha = 0.7f) else Xm5Colors.CardBorder
    val textColor = if (isHighRes) Xm5Colors.WarningAmber else Xm5Colors.TextSecondary
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (isHighRes) Xm5Colors.WarningAmberSoft else Xm5Colors.InactiveCircle)
            .border(1.dp, borderColor, RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = codecText,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                letterSpacing = 0.6.sp,
                fontWeight = FontWeight.Bold
            ),
            color = textColor
        )
    }
}

@Composable
fun SubScreenTopBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Xm5Colors.Background)
            .statusBarsPadding()
            .height(52.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = Xm5Colors.TextPrimary
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = Xm5Colors.TextPrimary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        actions()
    }
}
