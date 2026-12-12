package com.rinduramadan.app

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import es.antonborri.home_widget.HomeWidgetLaunchIntent
import es.antonborri.home_widget.HomeWidgetPlugin
import es.antonborri.home_widget.HomeWidgetProvider
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Widget Ayat Harian: satu ayat per hari, digambar besar dengan font mushaf
 * pilihan pengguna (penggambar bitmap yang sama dengan widget Hafalan), plus
 * terjemahan bila muat. Flutter menitipkan 7 hari ke depan (`ayat_json`),
 * jadi ayat berganti tiap tengah malam walau aplikasi tidak dibuka.
 * Ketuk = buka ayatnya di pembaca (`rinduramadan://ayat?s=..&a=..`).
 */
class AyatWidgetProvider : HomeWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        widgetData: SharedPreferences,
    ) {
        appWidgetIds.forEach { id ->
            val options = appWidgetManager.getAppWidgetOptions(id)
            appWidgetManager.updateAppWidget(id, buildViews(context, widgetData, options))
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        onUpdate(context, appWidgetManager, intArrayOf(appWidgetId), HomeWidgetPlugin.getData(context))
    }

    companion object {
        /** Entri hari [now] di data; bila tak ada, yang paling dekat sebelumnya, lalu yang pertama. */
        internal fun todayEntry(root: JSONObject, now: Long = System.currentTimeMillis()): JSONObject? {
            val days = root.optJSONArray("days") ?: return null
            if (days.length() == 0) return null
            val cal = Calendar.getInstance(TimeZone.getTimeZone(root.optString("tzId", "Asia/Jakarta")))
                .apply { timeInMillis = now }
            val key = "%04d-%02d-%02d".format(
                Locale.ROOT,
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH),
            )
            var fallback: JSONObject? = null
            for (i in 0 until days.length()) {
                val d = days.getJSONObject(i)
                val date = d.optString("date")
                if (date == key) return d
                if (date < key) fallback = d
            }
            return fallback ?: days.getJSONObject(0)
        }

        fun buildViews(context: Context, prefs: SharedPreferences, options: Bundle): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.ayat_widget_layout)
            val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: 250
            val heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).takeIf { it > 0 } ?: 120

            val root = prefs.getString("ayat_json", null)?.let {
                try { JSONObject(it) } catch (_: Exception) { null }
            }
            val entry = root?.let { todayEntry(it) }
            if (root == null || entry == null) {
                views.setOnClickPendingIntent(
                    R.id.aw_root,
                    HomeWidgetLaunchIntent.getActivity(context, MainActivity::class.java),
                )
                views.setViewVisibility(R.id.aw_ayah, View.GONE)
                views.setViewVisibility(R.id.aw_empty, View.VISIBLE)
                views.setViewVisibility(R.id.aw_translation, View.GONE)
                views.setTextViewText(R.id.aw_ref, "—")
                return views
            }

            val surah = entry.optInt("surah")
            val n = entry.optInt("n")
            views.setOnClickPendingIntent(
                R.id.aw_root,
                HomeWidgetLaunchIntent.getActivity(
                    context,
                    MainActivity::class.java,
                    Uri.parse("rinduramadan://ayat?s=$surah&a=$n"),
                ),
            )
            val surahName = entry.optString("name").uppercase()
            // sempit: cukup nama surah supaya tidak terpotong
            views.setTextViewText(R.id.aw_kicker, if (widthDp < 230) surahName else "AYAT HARI INI · $surahName")
            views.setTextViewText(R.id.aw_ref, "$surah:$n")

            val density = context.resources.displayMetrics.density
            val translation = entry.optString("tr")
            val ayahW = widthDp - 24
            // padding 18, kepala 15, jarak ayat 6; terjemahan (jarak 4) sebanyak
            // baris yang muat, maks. 3 - ayat minimal 60dp
            val fixed = 18 + 15 + 6
            val roomLines = (heightDp - fixed - AYAH_MIN_DP - 4) / TRANSLATION_LINE_DP
            val lines = minOf(roomLines, MAX_TRANSLATION_LINES, translationLines(context, translation, ayahW))
                .coerceAtLeast(0)
            val ayahH = heightDp - fixed - (if (lines > 0) 4 + lines * TRANSLATION_LINE_DP else 0)
            val bitmap = HafalanWidgetProvider.renderAyah(
                context,
                entry.optString("ar"),
                root.optString("font", "lpmq"),
                (ayahW * density).toInt().coerceAtLeast(60),
                (ayahH * density).toInt().coerceAtLeast(40),
                false,
            )
            views.setViewVisibility(R.id.aw_ayah, View.VISIBLE)
            views.setViewVisibility(R.id.aw_empty, View.GONE)
            views.setImageViewBitmap(R.id.aw_ayah, bitmap)
            views.setContentDescription(R.id.aw_ayah, "${entry.optString("name")} ayat $n")
            views.setViewVisibility(R.id.aw_translation, if (lines > 0) View.VISIBLE else View.GONE)
            views.setInt(R.id.aw_translation, "setMaxLines", lines.coerceAtLeast(1))
            views.setTextViewText(R.id.aw_translation, translation)
            return views
        }

        private const val AYAH_MIN_DP = 60
        private const val MAX_TRANSLATION_LINES = 3

        /** Tinggi satu baris terjemahan (11sp + jarak 2dp). */
        private const val TRANSLATION_LINE_DP = 15

        /** Jumlah baris [text] pada ukuran terjemahan (11sp) selebar [widthDp]. */
        private fun translationLines(context: Context, text: String, widthDp: Int): Int {
            if (text.isBlank()) return 0
            val metrics = context.resources.displayMetrics
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, metrics)
            }
            val width = (widthDp * metrics.density).toInt().coerceAtLeast(1)
            val layout = if (Build.VERSION.SDK_INT >= 23) {
                StaticLayout.Builder.obtain(text, 0, text.length, paint, width).build()
            } else {
                @Suppress("DEPRECATION")
                StaticLayout(text, paint, width, Layout.Alignment.ALIGN_CENTER, 1f, 0f, false)
            }
            return layout.lineCount
        }
    }
}
