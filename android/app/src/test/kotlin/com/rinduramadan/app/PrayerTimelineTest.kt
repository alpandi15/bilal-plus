package com.rinduramadan.app

import org.junit.Assert.assertEquals
import org.junit.Test

class PrayerTimelineTest {
    private val h = 60 * 60_000L

    // Subuh 4, Terbit 6, Dzuhur 12, Ashar 15, Maghrib 18, Isya 19 (jam)
    private val times = listOf(4, 6, 12, 15, 18, 19).map { it * h }
    private val centers = listOf(10f, 30f, 50f, 70f, 90f, 110f)

    private fun x(hour: Double) =
        PrayerWidgetArt.timelineX(times, centers, (hour * h).toLong(), 0L, 24 * h, 120f)

    @Test
    fun tepat_di_waktu_sholat_berada_di_tengah_kolomnya() {
        assertEquals(10f, x(4.0), 0.01f)
        assertEquals(70f, x(15.0), 0.01f)
        assertEquals(110f, x(19.0), 0.01f)
    }

    @Test
    fun di_antara_dua_waktu_bergeser_sebanding() {
        // Dzuhur 12 -> Ashar 15: jam 13.30 tepat di tengah
        assertEquals(60f, x(13.5), 0.01f)
    }

    @Test
    fun sebelum_subuh_dan_sesudah_isya_menuju_tepi() {
        assertEquals(0f, x(0.0), 0.01f)
        assertEquals(5f, x(2.0), 0.01f)
        // Isya 19 -> tengah malam 24: jam 21.30 tepat di tengah 110..120
        assertEquals(115f, x(21.5), 0.01f)
    }
}
