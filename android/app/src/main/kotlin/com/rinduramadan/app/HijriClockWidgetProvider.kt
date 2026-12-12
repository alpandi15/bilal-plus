package com.rinduramadan.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import es.antonborri.home_widget.HomeWidgetLaunchIntent
import es.antonborri.home_widget.HomeWidgetPlugin
import es.antonborri.home_widget.HomeWidgetProvider
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Jam dan hitung mundur berjalan langsung di launcher tanpa refresh per detik. */
class HijriClockWidgetProvider : HomeWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        widgetData: SharedPreferences,
    ) {
        if (appWidgetIds.isEmpty()) return
        val snapshot = ClockSnapshot(widgetData, System.currentTimeMillis())
        for (id in appWidgetIds) {
            val options = appWidgetManager.getAppWidgetOptions(id)
            appWidgetManager.updateAppWidget(id, buildViews(context, snapshot, options))
        }
        scheduleRefresh(context, snapshot)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        onUpdate(context, appWidgetManager, intArrayOf(appWidgetId))
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            REFRESH, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, javaClass))
                onUpdate(context, manager, ids)
            }
            else -> super.onReceive(context, intent)
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        context.getSystemService(AlarmManager::class.java)?.cancel(refreshIntent(context))
    }

    private fun scheduleRefresh(context: Context, snapshot: ClockSnapshot) {
        val at = minOf(snapshot.nextMidnight, snapshot.prayers?.next?.at ?: Long.MAX_VALUE) + 1_000
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = refreshIntent(context)
        // Izin alarm eksak yang sudah ada dipakai bila tersedia.
        if (Build.VERSION.SDK_INT >= 31 && !alarms.canScheduleExactAlarms()) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC, at, intent)
        } else {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC, at, intent)
            } catch (_: SecurityException) {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC, at, intent)
            }
        }
    }

    private fun refreshIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, javaClass).setAction(REFRESH), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val REFRESH = "com.rinduramadan.app.REFRESH_HIJRI_CLOCK"

        fun buildPreview(context: Context, prefs: SharedPreferences, options: Bundle, now: Long): RemoteViews =
            buildViews(context, ClockSnapshot(prefs, now), options, preview = true)

        private fun buildViews(
            context: Context,
            snapshot: ClockSnapshot,
            options: Bundle,
            preview: Boolean = false,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.hijri_clock_widget_layout)
            val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: 280
            val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).takeIf { it > 0 } ?: 200
            val compact = width < 240 || height < 195
            if (Build.VERSION.SDK_INT < 26) {
                val clockSize = minOf((height - 158f).coerceIn(24f, 68f), (width - 24f) / 2.6f)
                views.setTextViewTextSize(R.id.hcw_clock, TypedValue.COMPLEX_UNIT_SP, clockSize)
            }
            val prayerSize = if (width < 240) 10f else 11f
            views.setTextViewTextSize(R.id.hcw_previous, TypedValue.COMPLEX_UNIT_SP, prayerSize)
            views.setTextViewTextSize(R.id.hcw_next, TypedValue.COMPLEX_UNIT_SP, prayerSize)
            views.setInt(R.id.hcw_translation, "setMaxLines", if (compact) 2 else 3)
            views.setOnClickPendingIntent(
                R.id.hcw_root, HomeWidgetLaunchIntent.getActivity(context, MainActivity::class.java),
            )
            views.setString(R.id.hcw_clock, "setTimeZone", snapshot.zone.id)
            if (preview) {
                // Pratinjau debug memakai waktu simulasi supaya seluruh kartu konsisten.
                val time = SimpleDateFormat("HH:mm", Locale.ROOT).apply {
                    timeZone = snapshot.zone
                }.format(Date(snapshot.now))
                views.setCharSequence(R.id.hcw_clock, "setFormat12Hour", "'$time'")
                views.setCharSequence(R.id.hcw_clock, "setFormat24Hour", "'$time'")
            }
            views.setTextViewText(R.id.hcw_date, snapshot.dateLabel)
            views.setTextViewText(R.id.hcw_hijri, snapshot.prayers?.hijri?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.hijri_clock_no_date))

            val verse = snapshot.verse
            if (verse != null) {
                val surah = verse.getInt("surah")
                val number = verse.getInt("n")
                val reference = "$surah:$number"
                val fullReference = "${verse.getString("name")} $reference"
                views.setTextViewText(R.id.hcw_ref, if (width < 240) "QS $reference" else fullReference)
                views.setContentDescription(R.id.hcw_ref, fullReference)
                views.setTextViewText(R.id.hcw_translation, verse.getString("tr"))
                views.setOnClickPendingIntent(
                    R.id.hcw_verse,
                    HomeWidgetLaunchIntent.getActivity(
                        context, MainActivity::class.java, Uri.parse("rinduramadan://ayat?s=$surah&a=$number"),
                    ),
                )
            } else {
                views.setTextViewText(R.id.hcw_ref, context.getString(R.string.hijri_clock_verse_title))
                views.setTextViewText(R.id.hcw_translation, context.getString(R.string.hijri_clock_sync))
            }

            val previous = snapshot.prayers?.current
            val next = snapshot.prayers?.next
            views.setViewVisibility(R.id.hcw_previous_row, if (previous == null) View.GONE else View.VISIBLE)
            views.setImageViewResource(R.id.hcw_previous_icon, widgetPrayerIcon(previous?.key))
            views.setImageViewResource(R.id.hcw_next_icon, widgetPrayerIcon(next?.key))
            views.setViewVisibility(R.id.hcw_next_icon, if (next == null) View.GONE else View.VISIBLE)
            views.setTextViewText(R.id.hcw_previous, previous?.let { "${it.name} ${it.time}" })
            views.setTextViewText(R.id.hcw_next, next?.let { "${it.name} ${it.time}" }
                ?: context.getString(R.string.hijri_clock_no_schedule))
            views.setViewVisibility(R.id.hcw_countdown, if (next == null) View.GONE else View.VISIBLE)
            if (next != null) {
                views.setContentDescription(R.id.hcw_next, "Waktu berikutnya ${next.name} ${next.time}")
                views.setChronometerCountDown(R.id.hcw_countdown, true)
                val base = SystemClock.elapsedRealtime() + (next.at - snapshot.now)
                views.setChronometer(R.id.hcw_countdown, base, null, true)
            }
            return views
        }

    }
}

private class ClockSnapshot(prefs: SharedPreferences, val now: Long) {
    private val schedule = WidgetData.parse(prefs.getString("schedule_json", null))
    private val verses = prefs.getString("ayat_json", null)?.let {
        runCatching { JSONObject(it) }.getOrNull()
    }
    private val zoneId = schedule?.tzId ?: verses?.optString("tzId")?.takeIf { it.isNotBlank() }
    val zone: TimeZone = zoneId?.let(TimeZone::getTimeZone) ?: TimeZone.getDefault()
    private val date = Date(now)
    private val dayKey = format("yyyy-MM-dd", Locale.ROOT)

    val dateLabel = format("EEEE, d MMMM", Locale.forLanguageTag("id-ID"))
    val nextMidnight = Calendar.getInstance(zone).apply {
        timeInMillis = now
        add(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    val prayers = schedule?.let { WidgetState(it, now) }?.takeUnless { it.stale }?.let(::HijriClockState)
    val verse = runCatching { verses?.let { AyatWidgetProvider.todayEntry(it, now) } }.getOrNull()?.takeIf {
        it.optString("date") == dayKey && it.optInt("surah") in 1..114 && it.optInt("n") > 0 &&
            it.optString("name").isNotBlank() && it.optString("tr").isNotBlank()
    }

    private fun format(pattern: String, locale: Locale) =
        SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(date)
}
