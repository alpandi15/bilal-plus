package com.rinduramadan.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class HijriClockStateTest {
    private val zone = TimeZone.getTimeZone("Asia/Jakarta")
    private val times = listOf(4 to 30, 6 to 0, 12 to 5, 15 to 20, 18 to 0, 19 to 10)

    private fun at(day: Int, hour: Int, minute: Int = 0): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(2026, Calendar.DECEMBER, day, hour, minute)
        }.timeInMillis

    private fun day(day: Int) = DaySchedule(
        date = "2026-12-$day",
        times = PRAYER_KEYS.zip(times.map { (hour, minute) -> at(day, hour, minute) }).toMap(),
        labels = PRAYER_KEYS.zip(times.map { (hour, minute) -> "%02d:%02d".format(Locale.ROOT, hour, minute) }).toMap(),
        hijri = "Hijriah pagi $day",
        hijriAfterMaghrib = "Hijriah malam $day",
        jumat = day == 11,
    )

    private fun clock(now: Long) = HijriClockState(
        WidgetState(WidgetData("Jakarta", "WIB", zone.id, (10..12).map(::day)), now),
    )

    @Test
    fun sebelum_subuh_menampilkan_isya_kemarin() {
        val clock = clock(at(11, 2))
        assertEquals("Isya", clock.current?.name)
        assertEquals(at(10, 19, 10), clock.current?.at)
        assertEquals("Subuh", clock.next?.name)
    }

    @Test
    fun terbit_muncul_dan_dzuhur_mengikuti_label_jumat() {
        val sunrise = ClockPrayer("sunrise", "Terbit", "06:00", at(11, 6))
        assertEquals("Subuh", clock(at(11, 5)).current?.name)
        assertEquals(sunrise, clock(at(11, 5)).next)
        val clock = clock(at(11, 6))
        assertEquals(sunrise, clock.current)
        assertEquals(ClockPrayer("dhuhr", "Jumat", "12:05", at(11, 12, 5)), clock.next)
    }

    @Test
    fun tanggal_hijriah_berganti_saat_maghrib() {
        assertEquals("Hijriah pagi 11", clock(at(11, 17, 59)).hijri)
        val clock = clock(at(11, 18))
        assertEquals("Hijriah malam 11", clock.hijri)
        assertEquals("Maghrib", clock.current?.name)
        assertEquals("Isya", clock.next?.name)
    }

    @Test
    fun hitung_mundur_membutuhkan_jadwal_subuh_yang_tersimpan() {
        assertEquals(at(12, 4, 30), clock(at(11, 22)).next?.at)
        assertNull(clock(at(12, 22)).next)
    }
}
