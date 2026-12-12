import 'dart:convert';
import 'dart:io';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import 'package:rindu_ramadan/services/home_widget_service_io.dart';

/// Memastikan sinkronisasi widget layar utama benar-benar menghasilkan
/// jadwal kemarin dan 7 hari sejak hari ini, dan membersihkan atlas langit
/// lama (widget kini transparan). Channel `home_widget` & `path_provider`
/// dipalsukan supaya bisa jalan di mesin uji.
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('sync widget menulis jadwal kemarin dan 7 hari ke depan', () async {
    final outDir = Directory.systemTemp.createTempSync('widget').path;
    // atlas langit dari versi lama (s/d 1.19.2) masih tersimpan di perangkat
    final oldFrame = File('$outDir/sky_dawn_0.png')
      ..writeAsBytesSync([1, 2, 3]);
    final store = <String, Object?>{
      'sky_atlas_version': '3',
      'sky_dawn_0': oldFrame.path,
      'sky_nightquiet_5': '$outDir/sudah-tidak-ada.png',
    };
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

    // Ramadan untuk widget hitung mundur: 3 berurutan (termasuk yang baru
    // selesai bila masih suasana Idulfitri) lengkap dengan status tanggal
    final ramadan = jsonDecode(store['ramadan_json'] as String) as Map;
    final items = (ramadan['items'] as List).cast<Map>();
    expect(items, hasLength(3));
    expect(items[1]['hijriYear'], items[0]['hijriYear'] + 1);
    expect(items.first.keys, containsAll(['tentative', 'overridden']));

    // atlas lama dihapus: berkas & kuncinya, tanpa merender yang baru
    expect(oldFrame.existsSync(), isFalse);
    expect(
      store.entries.where((e) => e.key.startsWith('sky_') && e.value != null),
      isEmpty,
    );
  });
}
