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

    fun exists(context: Context, song: Song) = file(context, key(song)).isFile

    fun read(context: Context, song: Song): Bitmap? {
        val path = file(context, key(song))
        return if (path.isFile) BitmapFactory.decodeFile(path.path) else null
    }

    @Synchronized fun save(context: Context, song: Song, bitmap: Bitmap) {
        val target = file(context, key(song))
        if (target.exists() || bitmap.isRecycled || minOf(bitmap.width, bitmap.height) < 32) return
        val scale = minOf(1f, 200f / maxOf(bitmap.width, bitmap.height))
        var thumb = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1), true)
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
                if (temp.renameTo(target)) revision.update { it + 1 }
                return
            }
        }
    }

    suspend fun exchange(context: Context, address: String, msg: JSONObject): JSONObject? {
        val key = msg.optString("key")
        if (!key.matches(Regex("[a-f0-9]{64}"))) return null
        val dao = Xm5Database.getInstance(context).musicDao()
        val id = msg.optString("id").take(64)
        val play = dao.byId(address, id) ?: return null
        if (AlbumArt.key(play.song) != key) return null
        val target = file(context, key)
        if (msg.optString("op") == "coverData") {
            val encoded = msg.optString("data")
            if (target.exists() || encoded.length !in 1..12000) return null
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outMimeType == "image/jpeg" && bounds.outWidth in 32..200 && bounds.outHeight in 32..200) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { save(context, play.song, it) }
            }
            return null
        }
        val has = msg.optBoolean("has")
        if (has == target.isFile) return null
        val reply = JSONObject().put("address", address).put("key", key).put("id", id)
        return if (has) reply.put("op", "coverNeed")
        else reply.put("op", "coverData").put("data", Base64.encodeToString(target.readBytes(), Base64.NO_WRAP))
    }
}
