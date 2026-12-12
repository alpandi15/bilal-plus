package com.rinduramadan.app

internal fun widgetPrayerIcon(key: String?): Int = when (key) {
    "fajr" -> R.drawable.widget_ic_dawn
    "sunrise" -> R.drawable.widget_ic_sunrise
    "dhuhr" -> R.drawable.widget_ic_sun
    "asr" -> R.drawable.widget_ic_afternoon
    "maghrib" -> R.drawable.widget_ic_sunset
    "isha" -> R.drawable.widget_ic_crescent
    else -> 0
}
