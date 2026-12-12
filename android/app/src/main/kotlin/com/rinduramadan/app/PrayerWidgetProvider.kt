package com.rinduramadan.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import es.antonborri.home_widget.HomeWidgetLaunchIntent
import es.antonborri.home_widget.HomeWidgetPlugin
import es.antonborri.home_widget.HomeWidgetProvider
import kotlin.math.min

/**
 * Widget layar utama Jadwal Sholat, tema transparan seperti widget lainnya:
 * tanpa kartu, teks putih berbayangan dengan aksen mint. Disusun dengan View
 * native karena widget rumah Android tidak bisa menjalankan Flutter.
 *
 * Bagian-bagiannya:
 * - Garis hari: [PrayerWidgetArt.timeline] tepat di atas enam waktu sholat,
 *   titik "sekarang" digeser tiap widget di-refresh.
 * - Ornamen Ramadan/Idulfitri (hanya di musimnya): frame PNG transparan hasil
 *   render Flutter, disilangkan `ViewFlipper`.
 * - Jam: `TextClock` (zona waktu lokasi) - berdetik sendiri tiap detik.
 * - Hitung mundur: `Chronometer` mode hitung-mundur - jalan sendiri.
 * - Enam waktu sholat (ikon, nama, jam) + sorotan "berikutnya"/"sedang berlangsung".
 *
 * Datanya (jadwal 7 hari + lokasi) ditulis Flutter lewat
 * `home_widget_service_io.dart`. Refresh dijadwalkan sendiri lewat
 * AlarmManager: di tiap waktu sholat (sorotan berganti), tiap ~10
 * menit di siang hari (titik garis hari bergeser), dan tengah malam (tanggal).
 */
/** Jumlah frame ornamen musiman (sama dengan `atlasFrames` di Flutter). */
private const val ATLAS_FRAMES = 6

/** Di bawah lebar ini (dp) judul, detik & zona waktu disembunyikan. */
private const val NARROW_DP = 250

/**
 * Tinggi minimal (dp) tiap bagian. Isi lengkap butuh ±157dp; widget yang
 * lebih pendek melepas ikon waktu dulu, lalu garis hari, lalu tanggal Masehi
 * (tanggal hijriah selalu tampil).
 */
private const val ICONS_MIN_DP = 157
private const val TIMELINE_MIN_DP = 141
private const val DATE_MIN_DP = 129

/** Tinggi garis hari & jarak antarkolom sholat (prayer_widget_layout.xml), dp. */
private const val TIMELINE_DP = 12
private const val CELL_GAP_DP = 3f

/** Bawah tanggal hijriah & tinggi deretan waktu sholat (dp) - celah kembang api. */
private const val FIREWORKS_TOP_DP = 92f
private const val CELLS_HEIGHT_DP = 52f

private const val DAY_REFRESH_MS = 10L * 60 * 1000
private const val NIGHT_REFRESH_MS = 30L * 60 * 1000

class PrayerWidgetProvider : HomeWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        widgetData: SharedPreferences,
    ) {
        val now = System.currentTimeMillis()
        val data = WidgetData.parse(widgetData.getString("schedule_json", null))
        val state = data?.let { WidgetState(it, now) }

        appWidgetIds.forEach { id ->
            val options = appWidgetManager.getAppWidgetOptions(id)
            appWidgetManager.updateAppWidget(id, buildViews(context, widgetData, state, options))
        }

        scheduleNextRefresh(context, state)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        // ukuran widget berubah (diregangkan pengguna): gambar ulang sesuai ukuran baru
        onUpdate(context, appWidgetManager, intArrayOf(appWidgetId), HomeWidgetPlugin.getData(context))
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(refreshIntent(context))
    }

    /* ------------------------------------------------------------------ */

    companion object {
        /** Untuk WidgetPreviewActivity (debug): RemoteViews yang sama persis, pada jam [now]. */
        fun buildPreview(context: Context, prefs: SharedPreferences, options: Bundle, now: Long): RemoteViews {
            val data = WidgetData.parse(prefs.getString("schedule_json", null))
            return buildViews(context, prefs, data?.let { WidgetState(it, now) }, options)
        }

        private fun buildViews(
            context: Context,
            prefs: SharedPreferences,
            state: WidgetState?,
            options: Bundle,
        ): RemoteViews {
            val density = context.resources.displayMetrics.density
            val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: 320
            val heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).takeIf { it > 0 } ?: 150

            val night = state?.phase?.night ?: false
            val season = state?.season?.takeIf { it != "normal" }

            val views = RemoteViews(context.packageName, R.layout.prayer_widget_layout)
            views.setOnClickPendingIntent(
                R.id.widget_root,
                HomeWidgetLaunchIntent.getActivity(context, MainActivity::class.java),
            )

            // -------- ukuran: widget kecil memadatkan isinya --------
            val narrow = widthDp < NARROW_DP
            views.setViewVisibility(R.id.widget_title, if (narrow) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_clock_seconds, if (narrow) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_tz, if (narrow) View.GONE else View.VISIBLE)
            views.setTextViewTextSize(R.id.widget_clock, TypedValue.COMPLEX_UNIT_SP, if (narrow) 26f else 30f)
            views.setTextViewTextSize(R.id.widget_countdown, TypedValue.COMPLEX_UNIT_SP, if (narrow) 15f else 17f)
            val showTimeline = heightDp >= TIMELINE_MIN_DP && state != null
            val showDate = heightDp >= DATE_MIN_DP
            val showIcons = heightDp >= ICONS_MIN_DP
            views.setViewVisibility(R.id.widget_timeline, if (showTimeline) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widget_date, if (showDate) View.VISIBLE else View.GONE)
            // widget sempit: Terbit (bukan waktu sholat) dilepas supaya lima
            // waktu lainnya muat utuh
            val keys = if (narrow) PRAYER_KEYS.filterNot { it == "sunrise" } else PRAYER_KEYS
            views.setViewVisibility(R.id.cell_sunrise, if (narrow) View.GONE else View.VISIBLE)
            for (k in keys) {
                views.setViewVisibility(cellIconId(k), if (showIcons) View.VISIBLE else View.GONE)
                views.setTextViewTextSize(cellTimeId(k), TypedValue.COMPLEX_UNIT_SP, if (narrow) 10.5f else 11.5f)
                views.setTextViewTextSize(cellLabelId(k), TypedValue.COMPLEX_UNIT_SP, if (narrow) 6f else 7f)
                views.setFloat(cellLabelId(k), "setLetterSpacing", if (narrow) 0f else 0.04f)
            }

            // -------- garis hari --------
            if (showTimeline) {
                // kolom sholat sama lebar dengan jarak 3dp (lihat layout)
                val rowDp = widthDp - 24f
                val n = keys.size
                val cellDp = (rowDp - (n - 1) * CELL_GAP_DP) / n
                val centers = (0 until n).map { i -> (i * (cellDp + CELL_GAP_DP) + cellDp / 2) * density }
                val times = keys.map { state!!.today.times.getValue(it) }
                val x = PrayerWidgetArt.timelineX(
                    times, centers, state!!.now,
                    state.nextMidnight - WidgetState.ONE_DAY_MS, state.nextMidnight,
                    rowDp * density,
                )
                views.setImageViewBitmap(
                    R.id.widget_timeline,
                    PrayerWidgetArt.timeline((rowDp * density).toInt(), (TIMELINE_DP * density).toInt(), x, centers, density),
                )
            }

            // -------- ornamen Ramadan / Idulfitri --------
            views.removeAllViews(R.id.orn_flipper)
            val ornaments = if (season == null) emptyList() else ornamentRects(
                context, season, night, state.fireworks, state.data.location, widthDp, heightDp,
            )
            if (ornaments.isEmpty()) {
                views.setImageViewBitmap(R.id.orn_base, PrayerWidgetArt.blank(1, 1))
            } else {
                // anggaran memori bitmap RemoteViews (~6 byte/piksel layar):
                // tiap child flipper di-parcel terpisah walau bitmapnya sama -
                // urutan bolak-balik = 2*frames-2 child, plus 1 gambar dasar
                val dm = context.resources.displayMetrics
                val budget = 6L * dm.widthPixels * dm.heightPixels * 35 / 100
                var scale = density
                var frames = ATLAS_FRAMES
                fun totalBytes(n: Int, s: Float) = (2L * n - 1) * 4L * (widthDp * s).toLong() * (heightDp * s).toLong()
                while (totalBytes(frames, scale) > budget && scale > 1f) scale = (scale * 0.85f).coerceAtLeast(1f)
                while (totalBytes(frames, scale) > budget && frames > 2) frames--

                val w = (widthDp * scale).toInt()
                val h = (heightDp * scale).toInt()
                val scaled = ornaments.map { (key, r) ->
                    key to RectF(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale)
                }
                val images = (0 until frames).map { f ->
                    PrayerWidgetArt.ornaments(prefs, w, h, scaled.map { (key, r) -> "${key}_$f" to r })
                }
                // urutan bolak-balik (0,1,..,5,4,..,1): frame bersebelahan
                // selalu mirip, tak ada lompatan saat flipper berputar ulang
                views.setImageViewBitmap(R.id.orn_base, images[0])
                for (f in (0 until frames) + (frames - 2 downTo 1)) {
                    val frame = RemoteViews(context.packageName, R.layout.prayer_widget_frame)
                    frame.setImageViewBitmap(R.id.frame_image, images[f])
                    views.addView(R.id.orn_flipper, frame)
                }
            }

            // -------- isi --------
            if (state == null) {
                views.setTextViewText(R.id.widget_location, context.getString(R.string.widget_default_location))
                views.setString(R.id.widget_clock, "setTimeZone", null)
                views.setString(R.id.widget_clock_seconds, "setTimeZone", null)
                views.setTextViewText(R.id.widget_tz, "")
                views.setTextViewText(R.id.widget_date, "Buka aplikasi untuk menyinkronkan")
                views.setTextViewText(R.id.widget_hijri, "")
                views.setTextViewText(R.id.widget_next_label, context.getString(R.string.widget_default_label))
                views.setChronometer(R.id.widget_countdown, SystemClock.elapsedRealtime(), "--:--", false)
                for (k in PRAYER_KEYS) {
                    views.setTextViewText(cellLabelId(k), PRAYER_LABELS[k]!!.uppercase())
                    views.setTextViewText(cellTimeId(k), "--:--")
                    styleCell(context, views, k, isNext = false, isActive = false)
                }
                return views
            }

            views.setTextViewText(R.id.widget_location, state.data.location)
            views.setString(R.id.widget_clock, "setTimeZone", state.data.tzId)
            views.setString(R.id.widget_clock_seconds, "setTimeZone", state.data.tzId)
            views.setTextViewText(R.id.widget_tz, state.data.tz)
            views.setTextViewText(R.id.widget_date, state.dateLabel)
            // sempit: "29 Jumadil Awwal 1448 H" -> tanpa tahun supaya utuh
            views.setTextViewText(
                R.id.widget_hijri,
                if (narrow) state.hijriLabel.replace(Regex("""\s+\d+\s*H$"""), "") else state.hijriLabel,
            )

            val nextName = state.labelOf(state.next.key).uppercase()
            views.setTextViewText(R.id.widget_next_label, if (narrow) nextName else "MENUJU $nextName")
            // Jumat (laki-laki): pengingat menyegerakan diri ke masjid
            // (HR. Bukhari 877) menggantikan judul kartu sampai Ashar
            if (state.jumatReminder && !narrow) {
                views.setTextViewText(R.id.widget_title, "JUMAT · SEGERA KE MASJID")
                views.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, 8.5f)
                views.setFloat(R.id.widget_title, "setLetterSpacing", 0.06f)
            }
            // Chronometer memakai jam elapsedRealtime, bukan jam dinding
            val base = SystemClock.elapsedRealtime() + (state.next.at - state.now)
            views.setChronometerCountDown(R.id.widget_countdown, true)
            views.setChronometer(R.id.widget_countdown, base, null, true)

            for (k in PRAYER_KEYS) {
                views.setTextViewText(cellLabelId(k), state.labelOf(k).uppercase())
                views.setTextViewText(cellTimeId(k), state.today.labels[k] ?: "--:--")
                styleCell(
                    context, views, k,
                    isNext = k == state.next.key && !state.next.isTomorrow,
                    isActive = k == state.current,
                )
            }
            return views
        }

        /**
         * Sel waktu sholat: berikutnya = pil kaca mint, sedang berjalan =
         * tulisan & ikon mint, lainnya putih lembut.
         */
        private fun styleCell(context: Context, views: RemoteViews, key: String, isNext: Boolean, isActive: Boolean) {
            val accent = isNext || isActive
            val soft = context.getColor(if (accent) R.color.widget_mint else R.color.widget_soft)
            views.setInt(cellId(key), "setBackgroundResource", if (isNext) R.drawable.widget_cell_next else 0)
            views.setInt(cellIconId(key), "setColorFilter", if (isNext) 0xFFFFFFFF.toInt() else soft)
            views.setTextColor(cellLabelId(key), if (isNext) 0xFFFFFFFF.toInt() else soft)
            views.setTextColor(cellTimeId(key), if (isActive && !isNext) soft else 0xFFFFFFFF.toInt())
        }

        private fun cellIconId(key: String) = when (key) {
            "fajr" -> R.id.cell_fajr_icon
            "sunrise" -> R.id.cell_sunrise_icon
            "dhuhr" -> R.id.cell_dhuhr_icon
            "asr" -> R.id.cell_asr_icon
            "maghrib" -> R.id.cell_maghrib_icon
            else -> R.id.cell_isha_icon
        }

        private fun cellId(key: String) = when (key) {
            "fajr" -> R.id.cell_fajr
            "sunrise" -> R.id.cell_sunrise
            "dhuhr" -> R.id.cell_dhuhr
            "asr" -> R.id.cell_asr
            "maghrib" -> R.id.cell_maghrib
            else -> R.id.cell_isha
        }

        private fun cellLabelId(key: String) = when (key) {
            "fajr" -> R.id.cell_fajr_label
            "sunrise" -> R.id.cell_sunrise_label
            "dhuhr" -> R.id.cell_dhuhr_label
            "asr" -> R.id.cell_asr_label
            "maghrib" -> R.id.cell_maghrib_label
            else -> R.id.cell_isha_label
        }

        private fun cellTimeId(key: String) = when (key) {
            "fajr" -> R.id.cell_fajr_time
            "sunrise" -> R.id.cell_sunrise_time
            "dhuhr" -> R.id.cell_dhuhr_time
            "asr" -> R.id.cell_asr_time
            "maghrib" -> R.id.cell_maghrib_time
            else -> R.id.cell_isha_time
        }

        /**
         * Tempat lapisan ornamen (kanvas kecil hasil render Flutter, kunci
         * `orn_<musim>_<day|night>_<lapisan>`) dalam dp widget:
         * - lampion/ketupat di celah antara judul & lokasi - lebar keduanya
         *   diukur (nama lokasi panjang = celah sempit), dikecilkan bila
         *   celahnya sempit, dilewati bila terlalu sempit;
         * - kembang api (malam Idulfitri & takbiran Iduladha) di celah antara
         *   tanggal hijriah & deretan waktu sholat, hanya bila cukup tinggi.
         * Angka dp mengikuti prayer_widget_layout.xml.
         */
        private fun ornamentRects(
            context: Context,
            season: String,
            night: Boolean,
            fireworks: Boolean,
            location: String,
            widthDp: Int,
            heightDp: Int,
        ): List<Pair<String, RectF>> {
            val light = if (night) "night" else "day"
            val out = mutableListOf<Pair<String, RectF>>()

            val titleEnd = 12f + textWidthDp(context, context.getString(R.string.widget_title), 9.5f, 0.09f) + 8f
            val place = 11f + 3f + min(120f, textWidthDp(context, location, 10f, 0f))
            val placeStart = widthDp - 12f - place - 8f
            val band = placeStart - titleEnd
            // widget sempit: judul disembunyikan & lokasi pindah ke kiri - tak ada celah
            if (widthDp >= NARROW_DP && band >= 44f) {
                val w = min(band, 120f)
                val h = w * 72f / 120f
                val left = titleEnd + (band - w) / 2f
                out += "orn_${season}_${light}_hangers" to RectF(left, 0f, left + w, h)
            }

            if (night && fireworks) {
                val top = FIREWORKS_TOP_DP
                val gap = heightDp - CELLS_HEIGHT_DP - top
                if (gap >= 30f) {
                    val h = min(gap, 56f)
                    val w = min(h * 200f / 56f, widthDp * 0.6f)
                    val y = top + (gap - h) / 2f
                    out += "orn_${season}_night_fireworks" to RectF(16f, y, 16f + w, y + h)
                }
            }
            return out
        }

        /** Lebar teks sans-serif-medium [sp] dengan jarak huruf [spacing] em, dalam dp. */
        private fun textWidthDp(context: Context, text: String, sp: Float, spacing: Float): Float {
            val metrics = context.resources.displayMetrics
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, metrics)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                letterSpacing = spacing
            }
            return paint.measureText(text) / metrics.density
        }
    }

    /* ------------------------------------------------------------------ */

    private fun refreshIntent(context: Context): PendingIntent {
        val ids = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, PrayerWidgetProvider::class.java))
        val intent = Intent(context, PrayerWidgetProvider::class.java)
            .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
        return PendingIntent.getBroadcast(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Refresh berikutnya: waktu sholat berikutnya (+1 dtk), tengah malam,
     * atau jeda rutin - 10 mnt siang (titik garis hari bergeser), 30 mnt malam.
     * Alarm tak-eksak: cukup, tidak butuh izin khusus, hemat baterai.
     */
    private fun scheduleNextRefresh(context: Context, state: WidgetState?) {
        val now = System.currentTimeMillis()
        val periodic = now + if (state?.isDaytime == true) DAY_REFRESH_MS else NIGHT_REFRESH_MS
        var at = periodic
        if (state != null) {
            at = min(at, state.next.at + 1000)
            at = min(at, state.nextMidnight + 1000)
        }
        at = at.coerceAtLeast(now + 60_000)

        val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarm.setAndAllowWhileIdle(AlarmManager.RTC, at, refreshIntent(context))
    }
}
