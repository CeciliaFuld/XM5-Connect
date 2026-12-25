package com.xm5.connect.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xm5.connect.ui.theme.Xm5Colors

@Composable
internal fun StudioMenu(
    expanded: Boolean,
    dismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    DropdownMenu(
        expanded = expanded, onDismissRequest = dismiss,
        shape = RoundedCornerShape(18.dp),
        containerColor = Xm5Colors.CardSurface,
        border = BorderStroke(1.dp, Xm5Colors.CardBorder),
        shadowElevation = 12.dp,
        modifier = Modifier.widthIn(min = 192.dp),
        content = content
    )
}

@Composable
internal fun StudioAction(icon: ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val tint = if (danger) Xm5Colors.DangerRed else Xm5Colors.TextPrimary
    DropdownMenuItem(
        text = { Text(label, color = tint, fontSize = 14.sp) },
        leadingIcon = {
            Icon(icon, null, Modifier.size(19.dp), tint = if (danger) tint else Xm5Colors.SonyBlue)
        },
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 18.dp)
    )
}
