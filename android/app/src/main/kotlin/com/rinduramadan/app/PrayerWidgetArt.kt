package com.rinduramadan.app

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import java.io.File

/**
 * Penggambar lapisan grafis widget Jadwal Sholat (tema transparan). Dua bagian:
 *
 * 1. [ornaments] - ornamen musiman (lampion/ketupat/kembang api, PNG
 *    transparan hasil render Flutter) di kanvas transparan seukuran widget.
 *    Frame-frame-nya disilangkan ViewFlipper jadi animasi pelan.
 * 2. [timeline] - garis hari tipis tepat di atas enam waktu sholat: tiap
 *    waktu di tengah kolomnya, titik "sekarang" bergeser di antaranya.
 */
object PrayerWidgetArt {

    private const val SHADOW = 0x8C000915.toInt()

    fun ornaments(
        prefs: SharedPreferences,
        width: Int,
        height: Int,
        overlays: List<Pair<String, RectF>>,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        for ((key, rect) in overlays) {
            val path = prefs.getString(key, null) ?: continue
            val src = decodeScaled(path, rect.width().toInt().coerceAtLeast(1), rect.height().toInt().coerceAtLeast(1))
                ?: continue
            canvas.drawBitmap(src, null, rect, Paint(Paint.FILTER_BITMAP_FLAG))
            src.recycle()
        }
        return bmp
    }

    private fun decodeScaled(path: String, targetW: Int, targetH: Int): Bitmap? {
        val file = File(path)
        if (!file.exists()) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0) return null
        var sample = 1
        while (opts.outWidth / (sample * 2) >= targetW && opts.outHeight / (sample * 2) >= targetH) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /* --------------------------- garis hari --------------------------- */

    /**
     * Posisi "sekarang" (dp) di garis hari: tiap waktu sholat tepat di tengah
     * kolomnya ([centers], urut Subuh..Isya), di antaranya bergeser sebanding
     * waktu. Sebelum Subuh berangkat dari tepi kiri (tengah malam), sesudah
     * Isya menuju tepi kanan ([width], tengah malam berikutnya).
     */
    internal fun timelineX(
        times: List<Long>,
        centers: List<Float>,
        now: Long,
        dayStart: Long,
        dayEnd: Long,
        width: Float,
    ): Float {
        fun lerp(a: Float, b: Float, from: Long, to: Long): Float {
            if (to <= from) return b
            val t = ((now - from).toDouble() / (to - from)).coerceIn(0.0, 1.0).toFloat()
            return a + (b - a) * t
        }
        if (now < times.first()) return lerp(0f, centers.first(), dayStart, times.first())
        if (now >= times.last()) return lerp(centers.last(), width, times.last(), dayEnd)
        val i = times.indexOfLast { it <= now }
        return lerp(centers[i], centers[i + 1], times[i], times[i + 1])
    }

    /**
     * Garis hari [width]x[height] px: lintasan putus-putus samar, bagian yang
     * sudah lewat bergradasi mint, titik kecil di tiap waktu sholat ([ticks]),
     * dan titik "sekarang" ([x]) putih bercahaya.
     */
    fun timeline(width: Int, height: Int, x: Float, ticks: List<Float>, density: Float): Bitmap {
        val bmp = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val y = height / 2f
        val edge = 2f * density

        canvas.drawLine(
            edge, y, width - edge, y,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                strokeWidth = 1.2f * density
                strokeCap = Paint.Cap.ROUND
                color = 0x80EDF5FF.toInt()
                pathEffect = DashPathEffect(floatArrayOf(2f * density, 4f * density), 0f)
                setShadowLayer(1.5f * density, 0f, 0.5f * density, SHADOW)
            },
        )
        if (x > edge) {
            canvas.drawLine(
                edge, y, x, y,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    strokeWidth = 2f * density
                    strokeCap = Paint.Cap.ROUND
                    shader = LinearGradient(edge, 0f, x, 0f, 0x4D87DCC4, 0xFFD6F8EB.toInt(), Shader.TileMode.CLAMP)
                    setShadowLayer(1.5f * density, 0f, 0.5f * density, SHADOW)
                },
            )
        }
        val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { setShadowLayer(1.5f * density, 0f, 0.5f * density, SHADOW) }
        for (t in ticks) {
            tick.color = if (t <= x) 0xFFD6F8EB.toInt() else 0xB3EDF5FF.toInt()
            canvas.drawCircle(t, y, 1.6f * density, tick)
        }

        val glow = height / 2f
        canvas.drawCircle(
            x, y, glow,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    x, y, glow,
                    intArrayOf(0x8CFFFFFF.toInt(), 0x33D6F8EB, 0x00D6F8EB),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
                )
            },
        )
        val r = 3.4f * density
        canvas.drawCircle(x, y, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            setShadowLayer(2f * density, 0f, 0.5f * density, SHADOW)
        })
        canvas.drawCircle(x, y, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
            color = 0xFF87DCC4.toInt()
        })
        return bmp
    }

    /** Kanvas kosong (tanpa ornamen). */
    fun blank(width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
}
