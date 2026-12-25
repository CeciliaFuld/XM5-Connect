package com.xm5.connect.rules

/**
 * Local adaptive activity classification for XM5 Connect Adaptive Sound Control.
 */
enum class UserActivityState(
    val labelZh: String,
    val shortTitleZh: String
) {
    STILL("正在停留", "静止"),
    WALKING("正在步行", "步行"),
    RUNNING("正在跑步", "跑步"),
    IN_VEHICLE("正在乘车", "乘车")
}
