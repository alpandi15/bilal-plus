package com.rinduramadan.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import es.antonborri.home_widget.HomeWidgetLaunchIntent
import es.antonborri.home_widget.HomeWidgetPlugin
import es.antonborri.home_widget.HomeWidgetProvider
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.ceil

/**
 * Widget "Semangat Sholat" (3x2, bisa 4x2): satu pesan santai ala gen Z
 * sesuai keadaan sholat saat ini + checklist lima waktu (hanya tampilan).
 * Tidak ada tombol - ketukan di mana pun membuka halaman Ibadah.
 *
 * Pesannya tidak menghakimi: sholat yang terlewat/terlambat/qadha dijawab
 * dengan ajakan & semangat, bukan teguran. Urutan prioritas:
 * berhalangan > sholat berjalan belum dicentang > sebentar lagi masuk
 * (<= [SOON_MIN] menit) > puasa Tarwiyah/Arafah (& malam sebelumnya) >
 * ibadah hari ini turun dari biasanya (malam, [WidgetDecline]) >
 * lima waktu tuntas > ada yang terlewat hari ini >
 * tanggapan sholat terakhir (awal waktu/terlambat/qadha) > sholat berikutnya.
 * Variasi kalimat dipilih per hari (tidak berganti tiap refresh).
 *
 * Datanya sama dengan widget Ibadah Harian (`ibadah_json`, disusun
 * `tracker_widget_payload.dart`), termasuk centang tertunda dari widget itu.
 * Refresh dijadwalkan sendiri (AlarmManager tak-eksak): tiap ~5 menit
 * selama "X menit lalu/lagi" tampil, dan di setiap pergantian keadaan
 * (20 menit sebelum adzan, adzan, batas awal waktu, akhir waktu).
 */
class SemangatWidgetProvider : HomeWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        widgetData: SharedPreferences,
    ) {
        update(context, appWidgetManager, appWidgetIds, widgetData)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        update(context, appWidgetManager, intArrayOf(appWidgetId), HomeWidgetPlugin.getData(context))
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(refreshIntent(context))
    }

    companion object {
        /** "Bentar lagi ..." mulai sekian menit sebelum adzan. */
        private const val SOON_MIN = 20

        /** Lama tanggapan atas sholat yang baru dicatat tetap tampil. */
        private const val RESPONSE_MS = 2 * 60 * 60_000L

        /** Lama peringatan qadha tanpa uzur tampil sesudah dicatat. */
        private const val WARN_MS = 6 * 60 * 60_000L
        private const val MINUTE = 60_000L
        private const val LIVE_REFRESH_MS = 5 * MINUTE
        private const val IDLE_REFRESH_MS = 30 * MINUTE

        private val DOTS = listOf(
            Triple(R.id.sw_col_0, R.id.sw_dot_0, R.id.sw_name_0),
            Triple(R.id.sw_col_1, R.id.sw_dot_1, R.id.sw_name_1),
            Triple(R.id.sw_col_2, R.id.sw_dot_2, R.id.sw_name_2),
            Triple(R.id.sw_col_3, R.id.sw_dot_3, R.id.sw_name_3),
            Triple(R.id.sw_col_4, R.id.sw_dot_4, R.id.sw_name_4),
        )
        private val PRAYER_ICON_KEYS = PRAYER_KEYS.filterNot { it == "sunrise" }

        internal class Prayer(
            val id: Int,
            val name: String,
            val at: Long,
            val end: Long,
            val time: String,
            var done: Boolean,
            val excused: Boolean,
            var status: String?,
            /** Kapan dicentang (epoch ms; 0 bila tak diketahui). */
            val prayedMs: Long,
        )

        /** Isi widget saat ini: pesan & kapan perlu digambar ulang. */
        private class Mood(val message: String, val live: Boolean)

        private fun prayers(arr: JSONArray?): List<Prayer> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Prayer(
                    id = o.getInt("id"),
                    name = WidgetNames.sholat(
                        o.getString("name"), o.optLong("end", 0L), o.optBoolean("done", false),
                    ),
                    at = o.optLong("at", 0L),
                    end = o.optLong("end", 0L),
                    time = o.optString("time", ""),
                    done = o.optBoolean("done", false),
                    excused = o.optBoolean("excused", false),
                    status = o.optString("status", "").ifEmpty { null },
                    prayedMs = o.optLong("prayedMs", 0L),
                )
            }
        }

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, SemangatWidgetProvider::class.java))
            if (ids.isNotEmpty()) update(context, manager, ids, HomeWidgetPlugin.getData(context))
        }

        private fun update(
            context: Context,
            manager: AppWidgetManager,
            ids: IntArray,
            prefs: SharedPreferences,
        ) {
            val now = System.currentTimeMillis()
            ids.forEach { id ->
                manager.updateAppWidget(id, buildViews(context, prefs, manager.getAppWidgetOptions(id), now))
            }
            scheduleNextRefresh(context, prefs, now)
        }

        /* ------------------------------ data ------------------------------ */

        /** `ibadah_json` beserta data hari ini & besok. */
        private class Loaded(val root: JSONObject, val today: JSONObject, val tomorrow: JSONObject?)

        private fun load(prefs: SharedPreferences, now: Long): Loaded? {
            val root = prefs.getString("ibadah_json", null)?.let {
                try { JSONObject(it) } catch (_: Exception) { null }
            } ?: return null
            val cal = Calendar.getInstance(TimeZone.getTimeZone(root.optString("tzId", "Asia/Jakarta")))
                .apply { timeInMillis = now }
            val today = "%04d-%02d-%02d".format(
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH),
            )
            val days = root.optJSONArray("days") ?: return null
            val list = (0 until days.length()).map { days.getJSONObject(it) }
            val i = list.indexOfFirst { it.getString("date") == today }
            if (i < 0) return null
            return Loaded(root, list[i], list.getOrNull(i + 1))
        }

        /* ------------------------------ gambar ----------------------------- */

        fun buildViews(context: Context, prefs: SharedPreferences, options: Bundle, now: Long): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.semangat_widget_layout)
            views.setOnClickPendingIntent(
                R.id.sw_root,
                HomeWidgetLaunchIntent.getActivity(context, MainActivity::class.java, Uri.parse("rinduramadan://ibadah")),
            )

            val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it > 0 } ?: 250
            val heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).takeIf { it > 0 } ?: 150
            val loaded = load(prefs, now)
            if (loaded == null) {
                views.setTextViewText(R.id.sw_kicker, "SEMANGAT SHOLAT")
                views.setTextViewText(R.id.sw_count, "–/5")
                views.setTextViewText(R.id.sw_message, "Buka Bilal+ sebentar ya, biar widget ini ke-update ✨")
                DOTS.forEach { (col, _, _) -> views.setViewVisibility(col, View.GONE) }
                return views
            }

            val root = loaded.root
            val day = loaded.today

            // centang tertunda dari widget Ibadah Harian
            val sholat = prayers(day.optJSONArray("sholat"))
            val pending = IbadahWidgetProvider.pending(context, root.optLong("generatedAt", 0L))
            val date = day.getString("date")
            sholat.forEach { p ->
                val v = pending["$date|${p.id}"] ?: return@forEach
                if (v > 0 != p.done) {
                    p.done = v > 0
                    p.status = null
                }
            }
            val tomorrowSubuh = loaded.tomorrow?.let { prayers(it.optJSONArray("sholat")).firstOrNull() }
            val excused = day.optBoolean("excused", false)
            val onTimeMs = root.optInt("onTimeMinutes", 15) * MINUTE
            val seed = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.DAY_OF_YEAR) * 7

            views.setTextViewText(R.id.sw_kicker, day.optString("kicker", "SHOLAT HARI INI"))
            val counted = sholat.filter { !it.excused }
            views.setTextViewText(
                R.id.sw_count,
                if (excused || counted.isEmpty()) "rehat" else "${counted.count { it.done }}/${counted.size}",
            )

            // pesan: yang terpanjang yang muat di tinggi widget
            val maxLines = when {
                heightDp >= 170 -> 4
                heightDp >= 125 -> 3
                else -> 2
            }
            views.setInt(R.id.sw_message, "setMaxLines", maxLines)
            // widget pendek: huruf sedikit lebih kecil
            val textSp = if (heightDp < 130) 13f else 14f
            views.setTextViewTextSize(R.id.sw_message, TypedValue.COMPLEX_UNIT_SP, textSp)
            val room = (widthDp - 24).toFloat()
            // Hari Tarwiyah/Arafah (puasa sunnah) & malam sebelumnya
            val fastItem = day.optInt("fastItem", 0)
            var fastDone = day.optJSONArray("items")?.let { arr ->
                (0 until arr.length()).map { arr.getJSONObject(it) }
                    .firstOrNull { it.optInt("id") == fastItem }?.optBoolean("done", false)
            } ?: false
            pending["$date|$fastItem"]?.let { fastDone = it > 0 }
            val fast = Fast(
                today = day.optString("fast", "").ifEmpty { null },
                done = fastDone,
                tomorrow = loaded.tomorrow?.optString("fast", "")?.ifEmpty { null },
                maghrib = (sholat.firstOrNull { it.name == "Maghrib" } ?: sholat.getOrNull(3))?.at ?: 0L,
            )
            val counted5 = sholat.filter { !it.excused }
            val motivation = WidgetMotivation.lines(
                now,
                WidgetMotivation.Times(
                    subuh = sholat.getOrNull(0)?.at ?: 0L,
                    sunrise = sholat.getOrNull(0)?.end ?: 0L,
                    dzuhur = sholat.getOrNull(1)?.at ?: 0L,
                    ashar = sholat.getOrNull(2)?.at ?: 0L,
                    maghrib = sholat.getOrNull(3)?.at ?: 0L,
                    isya = sholat.getOrNull(4)?.at ?: 0L,
                ),
                WidgetMotivation.status(
                    day.optJSONArray("items"),
                    pending,
                    date,
                    allSholat = counted5.isNotEmpty() && counted5.all { it.done },
                ),
                seed,
            )
            // malam & ibadah hari ini turun dari rata-rata 7 hari: penyemangat
            val recent = if (root.has("recentRate")) root.optDouble("recentRate") else null
            val down = if (WidgetDecline.isDown(todayRate(day, pending, date), recent)) {
                WidgetDecline.lines(
                    day.optString("reason", "").ifEmpty { null },
                    day.optBoolean("note", false),
                ).let { Messages(it.first, it.second) }
            } else null
            val msgs = messages(sholat, tomorrowSubuh, excused, now, onTimeMs, fast, motivation, down)
            val salt = seed + (sholat.firstOrNull { !it.done }?.id ?: 0)
            fun rotate(list: List<String>): List<String> {
                val start = Math.floorMod(salt, list.size)
                return list.drop(start) + list.take(start)
            }
            // kalimat panjang bila muat, versi singkat bila tidak
            val message = (rotate(msgs.long) + rotate(msgs.short))
                .firstOrNull { lines(context, it, room, textSp) <= maxLines }
                ?: msgs.short.minByOrNull { it.length }!!
            views.setTextViewText(R.id.sw_message, message)
            views.setContentDescription(R.id.sw_root, message)

            // Ikon waktu untuk sholat yang terbuka, centang untuk yang selesai.
            val current = currentPrayer(sholat, now)
            DOTS.forEachIndexed { i, (col, dot, name) ->
                val p = sholat.getOrNull(i)
                if (p == null) {
                    views.setViewVisibility(col, View.GONE)
                    return@forEachIndexed
                }
                views.setViewVisibility(col, View.VISIBLE)
                views.setTextViewText(name, p.name)
                val isNow = p == current && !p.done && !p.excused
                views.setImageViewResource(
                    dot,
                    if (p.done && !p.excused) R.drawable.tracker_ic_check
                    else widgetPrayerIcon(PRAYER_ICON_KEYS[i]),
                )
                val color = context.getColor(when {
                    p.excused -> R.color.widget_muted
                    p.done || isNow -> R.color.widget_mint
                    else -> R.color.widget_soft
                })
                views.setInt(dot, "setColorFilter", color)
                views.setTextColor(name, color)
                val status = when {
                    p.excused -> "rehat"
                    p.done -> "tercatat"
                    isNow -> "waktunya sekarang"
                    else -> "belum tercatat"
                }
                views.setContentDescription(col, "${p.name}, $status")
            }
            return views
        }

        /**
         * % tuntas hari ini (0..1) seperti di aplikasi: sholat wajib
         * berbobot (`w`), rawatib dihitung per sholat, centang tertunda dari
         * widget Ibadah Harian ikut dihitung. Tanpa item = 1 (tidak turun).
         */
        private fun todayRate(day: JSONObject, pending: Map<String, Int>, date: String): Double {
            var total = 0.0
            var score = 0.0
            day.optJSONArray("sholat")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    if (o.optBoolean("excused", false)) continue
                    total += 1
                    val done = pending["$date|${o.optInt("id")}"]?.let { it > 0 } ?: o.optBoolean("done", false)
                    if (done) score += o.optDouble("w", 1.0)
                }
            }
            day.optJSONArray("items")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    if (o.optBoolean("excused", false)) continue
                    val id = o.optInt("id")
                    if (id == -1) {
                        // ringkasan rawatib: tiap sholat rawatib satu item
                        total += o.optInt("target", 0)
                        score += o.optInt("value", 0)
                        continue
                    }
                    total += 1
                    val done = pending["$date|$id"]?.let { v ->
                        if (o.optString("kind") == "counter") v >= o.optInt("target", 1) else v > 0
                    } ?: o.optBoolean("done", false)
                    if (done) score += 1
                }
            }
            return if (total == 0.0) 1.0 else score / total
        }

        /** Sholat yang waktunya sedang berjalan. */
        private fun currentPrayer(sholat: List<Prayer>, now: Long): Prayer? =
            sholat.lastOrNull { it.at in 1..now }?.takeIf { it.end > now }

        private fun minutes(ms: Long) = (ms / MINUTE).coerceAtLeast(1)

        /** Variasi pesan keadaan saat ini: [long] biasa & [short] untuk widget kecil. */
        internal class Messages(val long: List<String>, val short: List<String>)

        /** Puasa Tarwiyah/Arafah hari ini ([today]) / besok ([tomorrow]): "tarwiyah" / "arafah". */
        internal class Fast(val today: String?, val done: Boolean, val tomorrow: String?, val maghrib: Long)

        internal fun messages(
            sholat: List<Prayer>,
            tomorrowSubuh: Prayer?,
            excused: Boolean,
            now: Long,
            onTimeMs: Long,
            fast: Fast,
            motivation: WidgetMotivation.Lines,
            /** Penyemangat bila ibadah hari ini turun ([WidgetDecline]). */
            down: Messages? = null,
        ): Messages {
            if (excused) {
                return Messages(
                    listOf(
                        "Lagi berhalangan, santai dulu ya 🌸 Dzikir tetap jalan biar hati adem.",
                        "Rehat dulu, it's okay 🌸 Tetap jaga dzikir & doa ya.",
                        "Lagi libur sholat, istirahat yang cukup 🌸 Nanti kita gas bareng lagi.",
                    ),
                    listOf("Lagi rehat dulu ya 🌸", "Santai dulu, dzikir jalan 🌸"),
                )
            }
            // sholat berjalan & belum dicentang
            val current = currentPrayer(sholat, now)
            if (current != null && !current.done && !current.excused) {
                val n = current.name
                val m = minutes(now - current.at)
                if (now <= current.at + onTimeMs) {
                    return Messages(
                        listOf(
                            "$n udah masuk $m menit lalu. Sebelum sibuk lagi, sholat dulu yuk 🙌",
                            "Psst, $n udah mulai nih. Pause dulu scroll-nya, sholat bentar yuk 📿",
                            "Waktunya $n~ ambil wudhu dulu, sisanya bisa nanti 💧",
                            "Adzan $n udah $m menit lalu. Gas sekarang, masih awal waktu kok ⏰",
                            "$n udah on! Lima menit buat Allah, hati auto adem ✨",
                        ),
                        listOf("$n udah masuk, yuk sholat 🙌", "Waktunya $n, gas wudhu 💧"),
                    )
                }
                val until = hm(current.end, sholat, tomorrowSubuh)
                return Messages(
                    listOf(
                        "$n tinggal sampai $until. Jangan ditunda lagi, sholat sekarang ya 🙏",
                        "Awal waktu $n udah lewat. Berhenti dulu, sholat sekarang sebelum habis 💪",
                        "$n belum ditunaikan, waktunya sampai $until. Urusan lain bisa nunggu, sholat nggak 🕰️",
                    ),
                    listOf("Sholat $n sekarang 🙏", "Jangan tunda $n lagi 💪"),
                )
            }

            // sebentar lagi masuk
            val next = sholat.firstOrNull { it.at > now } ?: tomorrowSubuh?.takeIf { it.at > now }
            if (next != null && next.at - now <= SOON_MIN * MINUTE) {
                val n = next.name
                val m = minutes(next.at - now + MINUTE - 1)
                return Messages(
                    listOf(
                        "Bentar lagi $n, $m menit lagi. Siap-siap wudhu yuk 💧",
                        "$m menit lagi $n nih. Wrap up dulu kerjaannya ya ✨",
                        "Heads up: $n $m menit lagi. Biar bisa on time 🕰️",
                    ),
                    listOf("$n $m menit lagi, siap-siap 💧", "Bentar lagi $n ✨"),
                )
            }

            // puasa Tarwiyah/Arafah - sesudah urusan sholat yang mendesak
            fastMessages(fast, now)?.let { return it }

            // qadha tanpa uzur hari ini: ancaman dari dalil menemani selama
            // 6 jam sesudah dicatat (qadha karena uzur tidak diancam)
            sholat.lastOrNull {
                it.done && it.status == "qadha" &&
                    (if (it.prayedMs > 0) it.prayedMs else it.at) + WARN_MS > now
            }?.let {
                return Messages(
                    WidgetWarning.qadhaLong(it.name),
                    WidgetWarning.qadhaShort(it.name),
                )
            }

            // malam (sesudah adzan Isya) & ibadah hari ini turun: semangat
            // untuk besok - kecuali masih ada sholat terlewat (qadha dulu)
            val afterIsya = sholat.getOrNull(4)?.let { now >= it.at } ?: false
            val anyMissed = sholat.any { it.end in 1..now && !it.done && !it.excused }
            if (down != null && afterIsya && !anyMissed) return down

            val counted = sholat.filter { !it.excused }
            if (counted.isNotEmpty() && counted.all { it.done }) {
                val c = "${counted.size}/${counted.size}"
                // sesudah Isya pesan malam (tidur awal, jangan begadang)
                // sudah memuat pujian lima waktu
                val night = sholat.getOrNull(4)?.let { now >= it.at } ?: false
                if (night) return Messages(motivation.long, motivation.short)
                return Messages(
                    listOf(
                        "$c hari ini, masyaa Allah 🔥 Kamu keren!",
                        "Lima waktu beres semua ✨ Istirahat yang tenang ya.",
                        "Full combo $c 🏆 Semoga Allah terima semuanya.",
                    ),
                    listOf("$c, masyaa Allah 🔥", "Full combo hari ini 🏆"),
                )
            }

            // terlewat hari ini (waktunya habis, belum dicentang)
            val missed = sholat.filter { it.end in 1..now && !it.done && !it.excused }
            if (missed.size > 1) {
                val c = missed.size
                return Messages(
                    WidgetWarning.missedLong("$c sholat") + listOf(
                        "$c sholat terlewat. Itu utang ke Allah, qadha sekarang ya, jangan ditunda 🤲",
                        "Ada $c sholat terlewat. Segera qadha, lalu istighfar. Allah Maha Penerima taubat 🤲",
                        "$c sholat belum dicentang. Lupa mencatat? Centang. Terlewat? Qadha sekarang 🙏",
                    ),
                    listOf("$c sholat terlewat, qadha sekarang 🤲", "Segera qadha $c sholat 🙏") +
                        WidgetWarning.missedShort("$c sholat"),
                )
            }
            if (missed.size == 1) {
                val n = missed.single().name
                return Messages(
                    WidgetWarning.missedLong(n) + listOf(
                        "$n terlewat. Sholat itu kewajiban, qadha sekarang ya, jangan ditunda 🤲",
                        "$n belum tertunai. Segera qadha, lalu istighfar. Allah Maha Penerima taubat 🤲",
                        "$n belum dicentang. Lupa mencatat? Centang. Terlewat? Qadha sekarang 🙏",
                    ),
                    listOf("$n terlewat, qadha sekarang 🤲", "Segera qadha $n 🙏") +
                        WidgetWarning.missedShort(n),
                )
            }

            // tanggapan sholat terakhir yang dicatat
            // tanggapan hanya sesaat setelah sholatnya (±2 jam) - selebihnya
            // giliran pesan motivasi sesuai waktu
            val last = sholat.lastOrNull { it.done && !it.excused }
                ?.takeIf { (if (it.prayedMs > 0) it.prayedMs else it.at) + RESPONSE_MS > now }
            val upcoming = next?.name
            if (last != null) {
                val n = last.name
                when (last.status) {
                    "late" -> return Messages(
                        if (upcoming != null) listOf(
                            "$n udah tertunai, tapi telat. $upcoming harus di awal waktu ya ⏰",
                            "$n tertunai ✅ tapi telat. Siap-siap sebelum adzan $upcoming, pasti bisa!",
                            "Alhamdulillah $n tertunai. Pasang alarm buat $upcoming, jangan sampai telat lagi 🙌",
                        ) else listOf(
                            "$n tertunai ✅ tapi telat. Besok niatkan semua di awal waktu ya ✨",
                            "Alhamdulillah $n tertunai. Besok jangan sampai telat lagi ya 🙌",
                        ),
                        listOf("$n telat, next awal waktu ⏰", "Next jangan telat lagi ya ✅"),
                    )
                    "qadha" -> return Messages(
                        listOf(
                            "$n udah diqadha 🤲 Istighfar, dan jangan sampai terlewat lagi ya.",
                            "$n udah dibayar 🫡 Tapi qadha bukan kebiasaan" +
                                (upcoming?.let { ", $it harus tepat waktu." } ?: ", besok tepat waktu."),
                        ),
                        listOf("$n diqadha, jangan terulang 🤲", "Istighfar, next tepat waktu 🫡"),
                    )
                    "onTime" -> return Messages(
                        listOf(
                            "$n on time, keren banget! Pertahanin vibes-nya ✨",
                            "Masyaa Allah, $n tepat waktu 🔥 Keep it up!",
                            "$n di awal waktu ✅ Kamu lagi di jalur yang bener nih.",
                        ),
                        listOf("$n on time, keren! ✨", "$n tepat waktu 🔥"),
                    )
                    "jamak" -> return Messages(
                        listOf(
                            "$n udah dijamak, safarnya aman ✅ Semoga lancar & berkah ✨",
                            "Musafir tetap jaga sholat 💪 $n dijamak, nilainya penuh.",
                        ),
                        listOf("$n dijamak ✅", "Safar aman, sholat jalan 💪"),
                    )
                    "uzur" -> return Messages(
                        listOf(
                            "$n udah ditunaikan. Karena uzur, nggak berdosa - yang penting langsung dikerjakan 🤲",
                            "Uzur itu wajar, langsung qadha itu keren 💪 Jaga sholat berikutnya ya.",
                        ),
                        listOf("$n tertunai ✅", "Uzur, langsung qadha 💪"),
                    )
                }
            }

            // bawaan: motivasi sesuai waktu (pagi, Dhuha, siang, sore, malam,
            // larut) + sesekali pengingat sholat berikutnya
            val nextLine = next?.let {
                val t = it.time.ifEmpty { hm(it.at, sholat, tomorrowSubuh) }
                "Next up: ${it.name} jam $t. Pas adzan langsung gas ✨"
            }
            return Messages(
                motivation.long + listOfNotNull(nextLine),
                motivation.short,
            )
        }

        private fun fastMessages(fast: Fast, now: Long): Messages? {
            val beforeMaghrib = fast.maghrib == 0L || now < fast.maghrib
            if (fast.today != null && beforeMaghrib) {
                val arafah = fast.today == "arafah"
                return when {
                    fast.done -> Messages(
                        listOf(
                            if (arafah) "Semangat puasa Arafah-nya! Bentar lagi buka 🌙 Jangan lupa banyak doa ya 🤲"
                            else "Semangat puasa Tarwiyah-nya! Besok lanjut Arafah ya 🌙",
                        ),
                        listOf("Semangat puasanya 🌙", "Bentar lagi buka ✨"),
                    )
                    arafah -> Messages(
                        listOf(
                            "Hari Arafah nih! Puasa hari ini hapus dosa setahun lalu & setahun depan. Worth it banget 🌙",
                            "Hari Arafah, momen terbaik buat doa. Puasa & minta apa aja yuk 🤲",
                            "Hari Arafah vibes 🌙 Puasa yuk, pahalanya auto double combo ✨",
                        ),
                        listOf("Hari Arafah, puasa yuk 🌙", "Puasa Arafah yuk ✨"),
                    )
                    else -> Messages(
                        listOf(
                            "Hari Tarwiyah nih, pemanasan sebelum Arafah. Puasa yuk 🌙",
                            "8 Dzulhijjah, hari terbaik buat beramal. Gas puasa Tarwiyah ✨",
                        ),
                        listOf("Hari Tarwiyah, puasa yuk 🌙", "Puasa Tarwiyah yuk ✨"),
                    )
                }
            }
            if (fast.tomorrow != null && !beforeMaghrib) {
                return if (fast.tomorrow == "arafah") Messages(
                    listOf(
                        "Besok Hari Arafah! Niat puasa & pasang alarm sahur ya ⏰",
                        "Besok Arafah 🌙 Jangan lupa sahur, ini puasa yang paling worth it.",
                    ),
                    listOf("Besok Arafah, sahur ya ⏰", "Besok puasa Arafah 🌙"),
                ) else Messages(
                    listOf(
                        "Besok Tarwiyah, lusa Arafah 🌙 Niat puasa & siapin sahur ya.",
                        "Besok puasa Tarwiyah yuk, pasang alarm sahur dari sekarang ⏰",
                    ),
                    listOf("Besok Tarwiyah, sahur ya ⏰", "Besok puasa Tarwiyah 🌙"),
                )
            }
            return null
        }

        /** Jam "HH:mm" untuk [at], mengikuti label jadwal bila ada. */
        private fun hm(at: Long, sholat: List<Prayer>, tomorrowSubuh: Prayer?): String {
            (sholat + listOfNotNull(tomorrowSubuh)).firstOrNull { it.at == at && it.time.isNotEmpty() }
                ?.let { return it.time }
            val cal = Calendar.getInstance().apply { timeInMillis = at }
            return "%02d:%02d".format(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
        }

        /** Perkiraan jumlah baris [text] pada lebar [roomDp] ([sp], medium). */
        private fun lines(context: Context, text: String, roomDp: Float, sp: Float): Int {
            val metrics = context.resources.displayMetrics
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, metrics)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            val width = paint.measureText(text) / metrics.density
            // cadangan ±20% untuk pemenggalan per kata
            return ceil(width * 1.2f / roomDp).toInt().coerceAtLeast(1)
        }

        /* ----------------------------- refresh ----------------------------- */

        private fun refreshIntent(context: Context): PendingIntent {
            val ids = AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, SemangatWidgetProvider::class.java))
            val intent = Intent(context, SemangatWidgetProvider::class.java)
                .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            return PendingIntent.getBroadcast(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        /**
         * Refresh berikutnya: pergantian keadaan terdekat (20 mnt sebelum
         * adzan, adzan, batas awal waktu, akhir waktu), tiap 5 mnt selama
         * pesan memuat hitungan menit, selebihnya 30 mnt. Alarm tak-eksak.
         */
        private fun scheduleNextRefresh(context: Context, prefs: SharedPreferences, now: Long) {
            val loaded = load(prefs, now)
            var at = now + IDLE_REFRESH_MS
            if (loaded != null) {
                val onTimeMs = loaded.root.optInt("onTimeMinutes", 15) * MINUTE
                val all = prayers(loaded.today.optJSONArray("sholat")) +
                    prayers(loaded.tomorrow?.optJSONArray("sholat")).take(1)
                val edges = all.flatMap { listOf(it.at - SOON_MIN * MINUTE, it.at, it.at + onTimeMs, it.end) }
                edges.filter { it > now }.minOrNull()?.let { at = minOf(at, it + 1000) }
                val current = currentPrayer(all, now)
                val soon = all.any { it.at > now && it.at - now <= SOON_MIN * MINUTE }
                if ((current != null && !current.done) || soon) at = minOf(at, now + LIVE_REFRESH_MS)
            }
            at = at.coerceAtLeast(now + MINUTE)
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarm.setAndAllowWhileIdle(AlarmManager.RTC, at, refreshIntent(context))
        }
    }
}
