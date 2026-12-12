import 'dart:convert';
import 'dart:io';

import 'package:home_widget/home_widget.dart';

import '../models/prayer_models.dart';
import '../widgets/prayer_widget_ornament_frame.dart';
import '../widgets/sky/seasonal_ornaments.dart';
import 'hijri_calendar.dart';
import 'prayer_calculator.dart';
import 'ramadan_calendar.dart';

/// Nama kelas `AppWidgetProvider` Android, harus sama persis dengan
/// `android/app/src/main/kotlin/.../PrayerWidgetProvider.kt` dan
/// `RamadanWidgetProvider.kt`.
const _androidWidgetName = 'PrayerWidgetProvider';
const _androidRamadanWidgetName = 'RamadanWidgetProvider';

/// Berapa hari jadwal yang dititipkan ke widget, supaya ia tetap benar
/// (termasuk "Menuju Subuh" sesudah Isya dan pergantian hari) walau aplikasi
/// tidak dibuka berhari-hari.
const _scheduleDays = 7;

/// Jumlah frame animasi ornamen musiman. Kotlin menyilangkan (crossfade)
/// frame-frame ini lewat `ViewFlipper` dengan jeda [_atlasFrameStepMs] -
/// jadi sampel animasinya juga diambil tiap sekian ms supaya gerak lampion &
/// kembang api terasa menyambung.
const atlasFrames = 6;
const _atlasFrameStepMs = 1400.0;

/// Kunci atlas langit lama (latar widget sebelum tema transparan, s/d 1.19.2)
/// - hanya untuk dibersihkan dari perangkat pengguna.
const _oldSkyVariants = [
  'dawn',
  'morning',
  'noon',
  'dusk',
  'night',
  'nightquiet',
];

const _tzId = {
  TimezoneCode.wib: 'Asia/Jakarta',
  TimezoneCode.wita: 'Asia/Makassar',
  TimezoneCode.wit: 'Asia/Jayapura',
};

/// Versi ornamen musiman (lampion/ketupat/kembang api) - naikkan bila
/// rupanya berubah. Frame-nya hanya dirender bila Ramadan/Idulfitri jatuh
/// dalam [_scheduleDays] hari ke depan, jadi di luar musim tidak ada beban.
const _ornamentVersion = '1';

/// Menuliskan jadwal sholat [_scheduleDays] hari ke depan + lokasi ke
/// penyimpanan yang dibaca widget layar utama Android (`home_widget`), lalu
/// memicu widget itu memuat ulang. Saat Ramadan/Idulfitri mendekat, frame
/// ornamen musimannya juga dirender sekali.
///
/// Widget layar utama tidak bisa menjalankan Flutter, jadi tampilannya
/// (transparan) disusun native di `PrayerWidgetProvider.kt`: busur matahari
/// digambar Canvas native, jam & hitung mundurnya `TextClock` +
/// `Chronometer` yang berdetik sendiri tanpa aplikasi berjalan.
///
/// Dipanggil setiap kali jadwal atau lokasi (kemungkinan) berubah - lihat
/// `PrayerTimesCard` - BUKAN setiap detik.
Future<void> syncPrayerHomeWidget({
  required double latitude,
  required double longitude,
  required String locationName,
  HijriAnchors? hijriAnchors,
  bool male = false,
}) async {
  final anchors = hijriAnchors ?? HijriAnchors.none;
  try {
    final tz = timezoneFromLongitude(longitude);
    final today = todayInZone(tz);

    final days = <Map<String, Object>>[];
    final seasons = <SkySeason>{};
    // Jam Hijriah menampilkan Isya kemarin sebelum Subuh hari ini.
    for (var i = -1; i < _scheduleDays; i++) {
      final date = today.add(Duration(days: i));
      final s = calculatePrayerTimes(
        latitude: latitude,
        longitude: longitude,
        date: date,
      );
      days.add({
        'date': _ymd(date),
        for (final key in cardPrayers)
          key.name: s.times[key]!.millisecondsSinceEpoch,
        'labels': {for (final key in cardPrayers) key.name: s.labels[key]!},
        // Jumat (laki-laki): Dzuhur disebut Jumat + pengingat ke masjid
        'jumat': male && date.weekday == DateTime.friday,
        // tanggal hijriah hari ini dan sesudah Maghrib (hari hijriah
        // berganti saat Maghrib - sama dengan kartu di aplikasi)
        'hijri': anchors.fromGregorian(date).format(),
        'hijriAfterMaghrib': anchors
            .fromGregorian(date.add(const Duration(days: 1)))
            .format(),
        // suasana latar (Ramadan/Idulfitri/Iduladha) siang & sesudah
        // Maghrib, dan kembang api malamnya (dini hari & sesudah Maghrib)
        'season': skySeasonOf(anchors.fromGregorian(date)).name,
        'seasonAfterMaghrib': skySeasonOf(
          anchors.fromGregorian(date.add(const Duration(days: 1))),
        ).name,
        'fireworks': skyFireworksOf(anchors.fromGregorian(date)),
        'fireworksAfterMaghrib': skyFireworksOf(
          anchors.fromGregorian(date.add(const Duration(days: 1))),
        ),
      });
      seasons
        ..add(skySeasonOf(anchors.fromGregorian(date)))
        ..add(
          skySeasonOf(anchors.fromGregorian(date.add(const Duration(days: 1)))),
        );
    }

    final payload = jsonEncode({
      'location': locationName,
      'tz': tzLabel[tz],
      'tzId': _tzId[tz],
      'days': days,
    });
    await HomeWidget.saveWidgetData<String>('schedule_json', payload);
    await HomeWidget.updateWidget(androidName: 'HijriClockWidgetProvider');

    // Widget hitung mundur Ramadan: Ramadan yang baru selesai (bila masih
    // dalam suasana Idulfitri 1-3 Syawal), yang relevan sekarang, dan yang
    // berikutnya - supaya sesudah Idulfitri widget langsung menghitung tahun
    // depan walau aplikasi belum dibuka lagi. `startsAt` = Maghrib malam
    // sebelum tanggal 1 di lokasi ini - saat hari hijriah berganti.
    final ramadans = <Map<String, Object>>[];
    var r = relevantRamadan(
      today.subtract(const Duration(days: eidDays)),
      anchors,
    );
    for (var i = 0; i < 3; i++) {
      final eve = r.start.subtract(const Duration(days: 1));
      final startsAt = calculatePrayerTimes(
        latitude: latitude,
        longitude: longitude,
        date: DateTime.utc(eve.year, eve.month, eve.day),
      ).times[PrayerKey.maghrib]!;
      ramadans.add({
        'hijriYear': r.hijriYear,
        'start': _ymd(r.start),
        'end': _ymd(r.end),
        'days': r.days,
        'estimated': r.estimated,
        'tentative': r.tentative,
        'overridden': r.overridden,
        'startsAt': startsAt.millisecondsSinceEpoch,
      });
      r = relevantRamadan(r.end, anchors);
    }
    await HomeWidget.saveWidgetData<String>(
      'ramadan_json',
      jsonEncode({'tzId': _tzId[tz], 'items': ramadans}),
    );

    await _removeOldSkyAtlas();
    await _ensureOrnaments(seasons..remove(SkySeason.normal));

    await HomeWidget.updateWidget(androidName: _androidWidgetName);
    await HomeWidget.updateWidget(androidName: _androidRamadanWidgetName);
  } catch (_) {
    // widget belum dipasang / platform tidak didukung (mis. saat berjalan
    // di web atau desktop) - abaikan, ini bukan kegagalan yang fatal.
  }
}

/// Widget kini transparan: atlas langit lama (36 PNG) tak terpakai lagi.
/// Berkas & kuncinya dihapus sekali saja, ditandai kunci versinya.
Future<void> _removeOldSkyAtlas() async {
  final have = await HomeWidget.getWidgetData<String>('sky_atlas_version');
  if (have == null) return;
  for (final name in _oldSkyVariants) {
    for (var f = 0; f < atlasFrames; f++) {
      final key = 'sky_${name}_$f';
      final path = await HomeWidget.getWidgetData<String>(key);
      if (path != null) {
        try {
          await File(path).delete();
        } on FileSystemException {
          // sudah tidak ada - cukup hapus kuncinya
        }
      }
      await HomeWidget.saveWidgetData<String>(key, null);
    }
  }
  await HomeWidget.saveWidgetData<String>('sky_atlas_version', null);
}

/// Merender frame ornamen (latar transparan, kanvas kecil) untuk [seasons]
/// yang belum ada: siang & malam, [atlasFrames] frame per lapisan, kunci
/// `orn_<musim>_<day|night>_<hangers|fireworks>_<frame>` - ditempatkan
/// `PrayerWidgetProvider.kt` di atas widget Jadwal Sholat yang transparan.
Future<void> _ensureOrnaments(Set<SkySeason> seasons) async {
  if (seasons.isEmpty) return;
  final have = await HomeWidget.getWidgetData<String>('orn_version');
  final done = have != null && have.startsWith('$_ornamentVersion:')
      ? have.substring(_ornamentVersion.length + 1).split(',').toSet()
      : <String>{};
  final missing = seasons.where((s) => !done.contains(s.name)).toList();
  if (missing.isEmpty) return;
  for (final season in missing) {
    for (final night in [false, true]) {
      final light = night ? 'night' : 'day';
      final layers = [
        OrnamentLayer.hangers,
        // kembang api: malam Idulfitri & malam takbiran Iduladha - kapan
        // ditampilkan diatur flag `fireworks` per hari di schedule_json
        if (night && (season == SkySeason.eid || season == SkySeason.adha))
          OrnamentLayer.fireworks,
      ];
      for (final layer in layers) {
        for (var f = 0; f < atlasFrames; f++) {
          final frame = PrayerWidgetOrnamentFrame(
            season: season,
            night: night,
            layer: layer,
            clockMs: 20000 + f * _atlasFrameStepMs,
          );
          await HomeWidget.renderFlutterWidget(
            frame,
            key: 'orn_${season.name}_${light}_${layer.name}_$f',
            logicalSize: frame.size,
            pixelRatio: 3,
          );
          await Future<void>.delayed(const Duration(milliseconds: 40));
        }
      }
    }
    done.add(season.name);
    await HomeWidget.saveWidgetData<String>(
      'orn_version',
      '$_ornamentVersion:${done.join(',')}',
    );
  }
}

String _ymd(DateTime d) =>
    '${d.year}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';
