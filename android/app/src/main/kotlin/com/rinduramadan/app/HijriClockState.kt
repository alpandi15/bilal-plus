package com.rinduramadan.app

internal data class ClockPrayer(val key: String, val name: String, val time: String, val at: Long)

internal class HijriClockState(state: WidgetState) {
    val hijri = state.hijriLabel

    private val prayers = state.data.days
        .subList((state.todayIndex - 1).coerceAtLeast(0), (state.todayIndex + 2).coerceAtMost(state.data.days.size))
        .flatMap { day ->
            PRAYER_KEYS.map { key ->
                ClockPrayer(
                    key = key,
                    name = if (key == "dhuhr" && day.jumat) "Jumat" else PRAYER_LABELS.getValue(key),
                    time = day.labels.getValue(key),
                    at = day.times.getValue(key),
                )
            }
        }

    val current = prayers.lastOrNull { it.at <= state.now }
    val next = prayers.firstOrNull { it.at > state.now }
}
