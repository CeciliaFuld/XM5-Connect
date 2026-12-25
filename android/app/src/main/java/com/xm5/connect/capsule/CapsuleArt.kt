package com.xm5.connect.capsule

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import com.xm5.connect.model.HeadphoneColorway

/** Use the existing transparent three-quarter render, without running a GL surface in SystemUI. */
internal class CapsuleArt private constructor(val silhouette: Bitmap, val model: Bitmap) {
    private var cachedIcon: Pair<Int, Bitmap>? = null

    // The chip and the corner badge share one small icon on realme UI 7.
    // Draw the level into it and keep the corners transparent on the expanded panel.
    @Synchronized
    fun batteryIcon(level: Int): Bitmap {
        if (level !in 0..100) return model
        cachedIcon?.let { if (it.first == level) return it.second }
        val bitmap = Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 11f
            strokeCap = Paint.Cap.ROUND
            color = 0xFF606468.toInt()
        }
        canvas.drawCircle(90f, 90f, 82f, ring)
        if (level > 0) {
            ring.color = if (level <= 20) 0xFFFF9E7A.toInt() else 0xFF70EDAB.toInt()
            canvas.drawArc(8f, 8f, 172f, 172f, -90f, 3.6f * level, false, ring)
        }
        canvas.drawBitmap(model, null, Rect(27, 27, 153, 153), Paint(Paint.FILTER_BITMAP_FLAG))
        cachedIcon = level to bitmap
        return bitmap
    }

    companion object {
        val useRealmePanel = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            Build.BRAND.equals("realme", ignoreCase = true)

        private val cache = mutableMapOf<HeadphoneColorway, CapsuleArt>()

        @Synchronized fun get(context: Context, colorway: HeadphoneColorway): CapsuleArt =
            cache.getOrPut(colorway) {
                val options = BitmapFactory.Options().apply { inSampleSize = 1 }
                val image = context.assets.open(colorway.name + ".webp").use {
                    requireNotNull(BitmapFactory.decodeStream(it, null, options))
                }
                val icon = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
                val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val crop = Rect(image.width / 5, image.height / 20, image.width * 9 / 10, image.height * 19 / 20)
                Canvas(icon).drawBitmap(image, crop, Rect(16, 0, 128, 144), brush)
                val model = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
                // Lift only the headphone pixels. Transparent corners stay transparent
                // on black, tinted and light SystemUI surfaces.
                if (colorway == HeadphoneColorway.BLACK || colorway == HeadphoneColorway.MIDNIGHT_BLUE) {
                    val lift = if (colorway == HeadphoneColorway.BLACK) 44f else 22f
                    brush.colorFilter = android.graphics.ColorMatrixColorFilter(floatArrayOf(
                        1.45f, 0f, 0f, 0f, lift,
                        0f, 1.45f, 0f, 0f, lift,
                        0f, 0f, 1.45f, 0f, lift,
                        0f, 0f, 0f, 1f, 0f
                    ))
                }
                Canvas(model).drawBitmap(image, crop, Rect(36, 0, 284, 320), brush)
                CapsuleArt(icon, model)
            }
    }
}
