import 'dart:convert';
import 'dart:io';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import 'package:rindu_ramadan/services/home_widget_service_io.dart';

/// Memastikan sinkronisasi widget layar utama benar-benar menghasilkan
/// jadwal kemarin dan 7 hari sejak hari ini + atlas langit.
/// channel `home_widget` & `path_provider` dipalsukan supaya bisa jalan di
/// mesin uji. Folder keluarannya bisa dipakai memeriksa gambar secara
/// visual: set env ATLAS_OUT_DIR.
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('sync widget menulis jadwal kemarin dan 7 hari ke depan', () async {
    final outDir =
        Platform.environment['ATLAS_OUT_DIR'] ??
        Directory.systemTemp.createTempSync('atlas').path;
    final store = <String, Object?>{};
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

    messenger.setMockMethodCallHandler(const MethodChannel('home_widget'), (
      call,
    ) async {
      switch (call.method) {
        case 'saveWidgetData':
          store[call.arguments['id'] as String] = call.arguments['data'];
          return true;
        case 'getWidgetData':
          return store[call.arguments['id'] as String];
        case 'updateWidget':
          return true;
      }
      return null;
    });
    messenger.setMockMethodCallHandler(
      const MethodChannel('plugins.flutter.io/path_provider'),
      (call) async => outDir,
    );

    await syncPrayerHomeWidget(
      latitude: 3.5,
      longitude: 98.7,
      locationName: 'Kab. Deli Serdang',
    );

    final json = jsonDecode(store['schedule_json'] as String) as Map;
    expect(json['tz'], 'WIB');
    expect(json['tzId'], 'Asia/Jakarta');
    final days = (json['days'] as List).cast<Map>();
    expect(days, hasLength(8));
    final yesterday = DateTime.parse('${days[0]['date']}T00:00:00Z');
    final today = DateTime.parse('${days[1]['date']}T00:00:00Z');
    expect(today.difference(yesterday), const Duration(days: 1));
    expect(days.first, contains('isha'));
    expect(days[1], contains('fajr'));
    expect(days[1]['hijri'], contains(' H'));
    expect(days[1]['hijriAfterMaghrib'], contains(' H'));
    expect(store['sky_atlas_version'], isNotNull);

    // Ramadan untuk widget hitung mundur: 3 berurutan (termasuk yang baru
    // selesai bila masih suasana Idulfitri) lengkap dengan status tanggal
    final ramadan = jsonDecode(store['ramadan_json'] as String) as Map;
    final items = (ramadan['items'] as List).cast<Map>();
    expect(items, hasLength(3));
    expect(items[1]['hijriYear'], items[0]['hijriYear'] + 1);
    expect(items.first.keys, containsAll(['tentative', 'overridden']));

    for (final v in [
      'dawn',
      'morning',
      'noon',
      'dusk',
      'night',
      'nightquiet',
    ]) {
      for (var f = 0; f < atlasFrames; f++) {
        final path = store['sky_${v}_$f'] as String?;
        expect(path, isNotNull, reason: 'sky_${v}_$f');
        expect(File(path!).lengthSync(), greaterThan(1000), reason: path);
      }
    }
  });
}
