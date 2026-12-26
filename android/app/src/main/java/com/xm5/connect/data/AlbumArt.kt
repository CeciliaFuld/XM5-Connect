package com.xm5.connect.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs

// QQ Music sometimes supplies a grey musical note while the album art loads.
// Match its background, disc and note cutout, allowing for JPEG rounding.
internal fun isMusicPlaceholder(width: Int, height: Int, pixel: (Int, Int) -> Int): Boolean {
    if (width != height) return false
    fun matches(level: Int, x: Int, y: Int): Boolean {
        val color = pixel(x * width / 100, y * height / 100)
        return abs((color shr 16 and 255) - level) <= 10 &&
            abs((color shr 8 and 255) - level) <= 10 && abs((color and 255) - level) <= 10
    }
    return matches(51, 10, 10) && matches(51, 90, 10) && matches(51, 10, 90) &&
        matches(51, 90, 90) && matches(51, 50, 35) && matches(51, 44, 64) &&
        matches(51, 56, 64) && matches(91, 34, 42) && matches(91, 66, 42) &&
        matches(91, 34, 57) && matches(91, 66, 57) && matches(91, 40, 50) && matches(91, 62, 50)
}

/** Only compact, decoded artwork travels on the paired headset connection. */
internal object AlbumArt {
    val revision = MutableStateFlow(0)
    private const val MAX_BYTES = 9000

    fun key(song: Song): String {
        val name = listOf(song.title, song.artist, song.album).joinToString("\n") { it.trim().lowercase() }
        return MessageDigest.getInstance("SHA-256").digest(name.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun file(context: Context, key: String) = File(context.filesDir, "covers/$key.jpg")

    private fun Bitmap.placeholder() = isMusicPlaceholder(width, height, ::getPixel)

    private fun decode(path: File): Bitmap? {
        if (path.length() !in 1L..MAX_BYTES.toLong()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path.path, bounds)
        if (bounds.outWidth !in 32..200 || bounds.outHeight !in 32..200) return null
        return BitmapFactory.decodeFile(path.path)?.takeUnless { it.placeholder() }
    }

    fun exists(context: Context, song: Song) = decode(file(context, key(song))) != null

    suspend fun read(context: Context, song: Song): Bitmap? {
        decode(file(context, key(song)))?.let { return it }
        if (song.artist.isBlank()) return null
        val candidates = Xm5Database.getInstance(context).musicDao()
            .relatedCovers(song.title, song.artist, song.album)
            .filterNot { isPotPlayer(it.player) }
        // When no album was reported, don't guess between different editions.
        if (song.album.isBlank() && candidates.distinctBy { it.album }.size != 1) return null
        return candidates.firstNotNullOfOrNull { decode(file(context, key(it))) }
    }

    @Synchronized fun save(context: Context, song: Song, bitmap: Bitmap): Boolean {
        val target = file(context, key(song))
        if (decode(target) != null) return true
        if (bitmap.isRecycled || minOf(bitmap.width, bitmap.height) < 32) return false
        val scale = minOf(1f, 200f / maxOf(bitmap.width, bitmap.height))
        var thumb = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1), true)
        if (thumb.config == Bitmap.Config.HARDWARE) {
            thumb = thumb.copy(Bitmap.Config.ARGB_8888, false) ?: return false
        }
        if (minOf(thumb.width, thumb.height) < 32 || thumb.placeholder()) return false
        for (quality in listOf(84, 68, 50, 48)) {
            if (quality == 48) {
                thumb = Bitmap.createScaledBitmap(thumb, (thumb.width * .72f).toInt().coerceAtLeast(1),
                    (thumb.height * .72f).toInt().coerceAtLeast(1), true)
            }
            val out = ByteArrayOutputStream()
            if (thumb.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() <= MAX_BYTES) {
                target.parentFile?.mkdirs()
                val temp = File(target.path + ".part")
                temp.writeBytes(out.toByteArray())
                if (!temp.renameTo(target)) return false
                revision.update { it + 1 }
                return true
            }
        }
        return false
    }

    suspend fun exchange(context: Context, address: String, msg: JSONObject): JSONObject? {
        val key = msg.optString("key")
        if (!key.matches(Regex("[a-f0-9]{64}"))) return null
        val dao = Xm5Database.getInstance(context).musicDao()
        val id = msg.optString("id").take(64)
        val play = dao.byId(address, id) ?: return null
        if (isPotPlayer(play.song.player) || AlbumArt.key(play.song) != key) return null
        val target = file(context, key)
        val usable = decode(target) != null
        if (msg.optString("op") == "coverData") {
            val encoded = msg.optString("data")
            if (usable || encoded.length !in 1..12000) return null
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outMimeType == "image/jpeg" && bounds.outWidth in 32..200 && bounds.outHeight in 32..200) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { save(context, play.song, it) }
            }
            return null
        }
        val has = msg.optBoolean("has")
        if (!usable && !has) {
            val alternative = read(context, play.song) ?: return null
            if (!save(context, play.song, alternative)) return null
        } else if (has == usable) return null
        val reply = JSONObject().put("address", address).put("key", key).put("id", id)
        return if (has) reply.put("op", "coverNeed")
        else reply.put("op", "coverData").put("data", Base64.encodeToString(target.readBytes(), Base64.NO_WRAP))
    }
}
