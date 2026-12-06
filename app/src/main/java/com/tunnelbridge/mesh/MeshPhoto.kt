package com.tunnelbridge.mesh

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/** Foto pequena para a malha (Bluetooth é lento): lado maior 192 px, JPEG de até ~9 KB. */
object MeshPhoto {
    const val MAX_BYTES = 9_000

    fun thumb(jpeg: ByteArray): ByteArray? = try {
        if (jpeg.size <= MAX_BYTES && isSmall(jpeg)) jpeg else {
            val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            if (bmp == null) null else {
                var side = 192
                var out = ByteArray(0)
                var ok = false
                while (side >= 64 && !ok) {
                    val k = side.toFloat() / maxOf(bmp.width, bmp.height)
                    val w = maxOf(1, (bmp.width * minOf(k, 1f)).toInt())
                    val h = maxOf(1, (bmp.height * minOf(k, 1f)).toInt())
                    val sc = Bitmap.createScaledBitmap(bmp, w, h, true)
                    var q = 60
                    while (q >= 25) {
                        val bos = ByteArrayOutputStream()
                        sc.compress(Bitmap.CompressFormat.JPEG, q, bos)
                        out = bos.toByteArray()
                        if (out.size <= MAX_BYTES) { ok = true; break }
                        q -= 10
                    }
                    if (sc !== bmp) sc.recycle()
                    side -= 32
                }
                bmp.recycle()
                if (ok) out else null
            }
        }
    } catch (_: Exception) { null }

    private fun isSmall(jpeg: ByteArray): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
        return maxOf(o.outWidth, o.outHeight) <= 256
    }
}
