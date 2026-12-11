package com.rinduramadan.app

private val clockPrayerKeys = PRAYER_KEYS.filterNot { it == "sunrise" }

internal data class ClockPrayer(val name: String, val time: String, val at: Long)

internal class HijriClockState(state: WidgetState) {
    val hijri = state.hijriLabel

    private val prayers = state.data.days
        .subList((state.todayIndex - 1).coerceAtLeast(0), (state.todayIndex + 2).coerceAtMost(state.data.days.size))
        .flatMap { day ->
            clockPrayerKeys.map { key ->
                ClockPrayer(
                    name = if (key == "dhuhr" && day.jumat) "Jumat" else PRAYER_LABELS.getValue(key),
                    time = day.labels.getValue(key),
                    at = day.times.getValue(key),
                )
            }
        }

    val current = prayers.lastOrNull { it.at <= state.now }
    val next = prayers.firstOrNull { it.at > state.now }
}
