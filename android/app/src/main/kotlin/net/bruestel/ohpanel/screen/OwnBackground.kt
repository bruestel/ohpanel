package net.bruestel.ohpanel.screen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.security.MessageDigest

/**
 * The pictures of one's own behind the pages (display.background_picture, sent by the web interface): in the app's
 * files, each by an id made from its bytes, so the configuration names just that one. The theme (display.background)
 * keeps the colours; without a picture, or with one that is not there, its own picture shows.
 */
object OwnBackground {
    private const val TAG = "OHpanel.Background"
    const val MAX_BYTES = 8 * 1024 * 1024
    private const val KEPT = 4   // beside the one in use: tried and not saved, or the one before
    private val ID = Regex("[0-9a-f]{16}")

    private fun dir(context: Context) = File(context.filesDir, "backgrounds")

    fun file(context: Context, id: String): File? = if (ID.matches(id)) File(dir(context), id).takeIf { it.isFile } else null

    internal fun idOf(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).take(8).joinToString("") { "%02x".format(it) }

    /** Kept, its id; null when it is no picture Android can read. [inUse]: the saved configuration's, never deleted here. */
    @Synchronized
    fun store(context: Context, bytes: ByteArray, inUse: String): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val id = idOf(bytes)
        val d = dir(context).apply { mkdirs() }
        val part = File(d, "$id.part")
        // on the disk before the configuration that names it: a power cut leaves both or neither
        java.io.FileOutputStream(part).use { it.write(bytes); it.fd.sync() }
        check(part.renameTo(File(d, id))) { "could not be stored" }
        File(d, id).setLastModified(System.currentTimeMillis())
        d.listFiles().orEmpty().filter { it.name != id && it.name != inUse }.sortedByDescending { it.lastModified() }
            .drop(KEPT - 1).forEach { it.delete() }
        return id
    }

    fun clear(context: Context): Boolean = dir(context).deleteRecursively().also { synchronized(shown) { shown.clear() } }

    /** The last ones drawn, by id and size. */
    private val shown = object : LinkedHashMap<String, ImageBitmap>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 2
    }

    private fun key(id: String, w: Int, h: Int, dim: Int, light: Boolean) = "$id-${w}x$h-$dim-$light"

    /** [picture], if it was made before. */
    fun ready(id: String, w: Int, h: Int, dim: Int, light: Boolean): ImageBitmap? = synchronized(shown) { shown[key(id, w, h, dim, light)] }

    /**
     * The picture cut to the screen, its middle, at the screen's own size, [dim] % of black over it -- white with a
     * [light] theme, its text being dark: all in the one picture, drawn as fast as a theme's.
     */
    fun picture(context: Context, id: String, w: Int, h: Int, dim: Int, light: Boolean): ImageBitmap? {
        if (id.isEmpty() || w <= 0 || h <= 0) return null
        val key = key(id, w, h, dim, light)
        synchronized(shown) { shown[key]?.let { return it } }
        val f = file(context, id) ?: return null
        return runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            var sample = 1
            while (o.outWidth / (sample * 2) >= w && o.outHeight / (sample * 2) >= h) sample *= 2
            val pic = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            out.eraseColor(Color.BLACK)   // under a picture's transparent parts
            val (l, t, cw, ch) = cut(pic.width, pic.height, w, h)
            Canvas(out).drawBitmap(pic, Rect(l, t, l + cw, t + ch), Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
            pic.recycle()
            if (dim > 0) Canvas(out).drawColor((dim.coerceAtMost(100) * 255 / 100 shl 24) or (if (light) 0xFFFFFF else 0))
            out.setHasAlpha(false)
            out.asImageBitmap().also { synchronized(shown) { shown[key] = it } }
        }.onFailure { Log.w(TAG, "$id: ${it.message}") }.getOrNull()
    }

    /** The part of a [pw] x [ph] picture that fills [w] x [h]: its middle, as left, top, width, height. */
    internal fun cut(pw: Int, ph: Int, w: Int, h: Int): List<Int> {
        val cw = minOf(pw.toLong(), ph.toLong() * w / h).toInt().coerceAtLeast(1)
        val ch = minOf(ph.toLong(), pw.toLong() * h / w).toInt().coerceAtLeast(1)
        return listOf((pw - cw) / 2, (ph - ch) / 2, cw, ch)
    }
}
