import 'dart:io';
import 'dart:convert';

import 'package:drift/native.dart';
import 'package:flutter_test/flutter_test.dart';

import 'package:rindu_ramadan/db/app_database.dart';
import 'package:rindu_ramadan/services/backup_service.dart';
import 'package:rindu_ramadan/services/hutang_sholat.dart';

AppDatabase _db() => AppDatabase(NativeDatabase.memory());

void main() {
  late AppDatabase db;
  setUp(() => db = _db());
  tearDown(() => db.close());

  test('tambah & bayar: sisa per waktu, tidak bisa membayar lebih', () async {
    final dao = db.ibadahDao;
    await dao.addSholatQadha('subuh', 10);
    await dao.addSholatQadha('isya', 3);
    expect(await dao.paySholatQadha('subuh', 4, date: '2026-10-31'), 4);
    // hanya 3 sisa isya
    expect(await dao.paySholatQadha('isya', 9, date: '2026-10-31'), 3);
    expect(await dao.paySholatQadha('isya', 1, date: '2026-10-31'), 0);
    expect(await dao.sholatQadhaRemaining(), {'subuh': 6, 'isya': 0});
  });

  test('ringkasan: progres, kecepatan & perkiraan lunas', () async {
    final dao = db.ibadahDao;
    await dao.addSholatQadha('subuh', 30);
    await dao.paySholatQadha('subuh', 14, date: '2026-10-31');
    final d = sholatDebt(
      await dao.sholatQadhaEntriesAll(),
      today: '2026-10-31',
    );
    expect((d.added, d.paid, d.left), (30, 14, 16));
    expect(d.paidPerDay, closeTo(1, 1e-9)); // 14 dalam 14 hari
    expect(d.daysToSettle, 16);
    expect(d.fraction, closeTo(14 / 30, 1e-9));
    // terlalu sedikit pembayaran: tanpa perkiraan
    await dao.addSholatQadha('isya', 1);
    final few = sholatDebt(
      (await dao.sholatQadhaEntriesAll())
          .where((e) => e.count > 0 || e.count == -14)
          .map((e) => e.count == -14 ? e.copyWith(count: -2) : e)
          .toList(),
      today: '2026-10-31',
    );
    expect(few.daysToSettle, isNull);
    // pembayaran lama tidak menghitung kecepatan
    final old = sholatDebt(
      await dao.sholatQadhaEntriesAll(),
      today: '2026-12-31',
    );
    expect(old.daysToSettle, isNull);
  });

  test('hapus entri membatalkan', () async {
    final dao = db.ibadahDao;
    await dao.addSholatQadha('ashar', 2);
    final e = (await dao.sholatQadhaEntriesAll()).single;
    await dao.deleteSholatQadha(e.id);
    expect(await dao.sholatQadhaRemaining(), isEmpty);
  });

  test(
    'pembayaran dari catatan mengisi tanggal asal dan dapat dibatalkan',
    () async {
      final dao = db.ibadahDao;
      final subuh = (await dao.watchItems().first).firstWhere(
        (i) => i.key == 'subuh',
      );
      const first = '2026-10-01', second = '2026-10-03', paidOn = '2026-10-31';
      expect(
        await Future.wait([
          dao.addSholatQadha('subuh', 1, source: 'catatan', date: second),
          dao.addSholatQadha('subuh', 1, source: 'catatan', date: second),
        ]),
        [true, false],
      );
      await dao.addSholatQadha('subuh', 2);
      await dao.addSholatQadha('subuh', 1, source: 'catatan', date: first);

      expect(await dao.paySholatQadha('subuh', 1, date: paidOn), 1);
      final original = (await db.select(db.ibadahLogs).getSingle());
      expect(
        (original.date, original.itemId, original.value),
        (first, subuh.id, 1),
      );
      expect(original.qadhaPaidOn, paidOn);
      expect(original.prayedAt, isNull);
      final entries = await dao.sholatQadhaEntriesAll();
      expect(
        await dao.deleteSholatQadha(
          entries.singleWhere((e) => e.date == first).id,
        ),
        isFalse,
      );

      // Catatan yang kemudian diisi pengguna tetap dipertahankan.
      await dao.setValue(second, subuh.id, 1, place: 'masjid');
      expect(await dao.paySholatQadha('subuh', 3, date: paidOn), 3);
      expect(await dao.sholatQadhaPaidBetween(paidOn, paidOn), 4);
      expect(await dao.sholatQadhaRemaining(), {'subuh': 0});
      final backup =
          jsonDecode(jsonEncode(await BackupService(db).export()))
              as Map<String, dynamic>;
      final restored = _db();
      addTearDown(restored.close);
      await BackupService(restored).import(backup, mode: ImportMode.replace);
      await BackupService(restored).import(backup, mode: ImportMode.merge);
      final restoredDao = restored.ibadahDao;
      expect(await restoredDao.sholatQadhaRemaining(), {'subuh': 0});
      final payments = (await restoredDao.sholatQadhaEntriesAll())
          .where((e) => e.count < 0)
          .toList();
      expect(payments.map((e) => e.recordDates), [
        [first],
        [second],
      ]);
      expect(await restoredDao.deleteSholatQadha(payments.first.id), isTrue);
      final remainingLog = await restored
          .select(restored.ibadahLogs)
          .getSingle();
      expect(
        (remainingLog.date, remainingLog.qadhaPaidOn, remainingLog.place),
        (second, null, 'masjid'),
      );
      expect(await restoredDao.sholatQadhaRemaining(), {'subuh': 1});
      expect(await restoredDao.paySholatQadha('subuh', 1, date: paidOn), 1);
      expect(
        (await restored.select(restored.ibadahLogs).get())
            .where((l) => l.qadhaPaidOn == paidOn)
            .single
            .date,
        first,
      );
    },
  );

  test(
    'dari catatan: hanya yang belum tercatat, bukan hari berhalangan',
    () async {
      final dao = db.ibadahDao;
      final items = await dao.watchItems().first;
      int id(String k) => items.firstWhere((i) => i.key == k).id;
      // 10-01 tercatat lengkap kecuali isya; 10-02 berhalangan; 10-03 kosong
      for (final k in ['subuh', 'dzuhur', 'ashar', 'maghrib']) {
        await dao.setValue('2026-10-01', id(k), 1);
      }
      await dao.setExcused('2026-10-02', true);
      final data = await dao.loadRange('2026-09-01', '2026-10-04');
      final missed = missedFromRecords(
        data,
        today: '2026-10-04',
        already: {'2026-10-03|subuh'},
      );
      final got = {for (final m in missed) '${m.date}|${m.prayer}'};
      expect(got, contains('2026-10-01|isya'));
      expect(got, isNot(contains('2026-10-01|subuh')));
      expect(got.where((g) => g.startsWith('2026-10-02')), isEmpty);
      expect(got, isNot(contains('2026-10-03|subuh'))); // sudah pernah dipilih
      expect(got, contains('2026-10-03|dzuhur'));
      // sebelum catatan pertama tidak dianggap terlewat
      expect(got.where((g) => g.compareTo('2026-10-01') < 0), isEmpty);
    },
  );

  test('cadangan: bulat-balik & gabung tanpa ganda', () async {
    final dao = db.ibadahDao;
    await dao.addSholatQadha('subuh', 5, note: 'tahun lalu');
    await dao.paySholatQadha('subuh', 2, date: '2026-10-30');
    final data = await BackupService(db).export();
    expect((data['sholatQadha'] as List), hasLength(2));

    final other = _db();
    await BackupService(other).import(data, mode: ImportMode.replace);
    expect(await other.ibadahDao.sholatQadhaRemaining(), {'subuh': 3});
    // gabung dua kali: tidak menggandakan
    await BackupService(other).import(data, mode: ImportMode.merge);
    expect(await other.ibadahDao.sholatQadhaRemaining(), {'subuh': 3});
    await other.close();
  });

  test('cadangan lama tanpa hutang sholat tetap terbaca', () async {
    final data = await BackupService(db).export();
    data.remove('sholatQadha');
    final other = _db();
    await other.ibadahDao.addSholatQadha('isya', 1);
    await BackupService(other).import(data, mode: ImportMode.merge);
    expect(await other.ibadahDao.sholatQadhaRemaining(), {'isya': 1});
    await BackupService(other).import(data, mode: ImportMode.replace);
    expect(await other.ibadahDao.sholatQadhaRemaining(), isEmpty);
    await other.close();
  });

  test('migrasi v9 -> v10: tabel dibuat, data lama utuh', () async {
    final dir = Directory.systemTemp.createTempSync('hutang');
    final file = File('${dir.path}/db.sqlite');
    var d = AppDatabase(NativeDatabase(file));
    final subuh = (await d.ibadahDao.watchItems().first).firstWhere(
      (i) => i.key == 'subuh',
    );
    await d.ibadahDao.setValue('2026-10-01', subuh.id, 1);
    await d.customStatement('DROP TABLE sholat_qadha_entries');
    await d.customStatement('PRAGMA user_version = 9');
    await d.close();

    d = AppDatabase(NativeDatabase(file));
    expect((await d.select(d.ibadahLogs).getSingle()).value, 1);
    await d.ibadahDao.addSholatQadha('subuh', 2);
    expect(await d.ibadahDao.sholatQadhaRemaining(), {'subuh': 2});
    await d.close();
    dir.deleteSync(recursive: true);
  });

  test(
    'migrasi v12: pembayaran lama tetap dihitung dan pembayaran baru menandai sisa catatan',
    () async {
      final dir = Directory.systemTemp.createTempSync('hutang');
      addTearDown(() => dir.deleteSync(recursive: true));
      final file = File('${dir.path}/db.sqlite');
      var d = AppDatabase(NativeDatabase(file));
      await d.ibadahDao.addSholatQadha(
        'ashar',
        1,
        source: 'catatan',
        date: '2026-09-01',
      );
      await d.ibadahDao.addSholatQadha(
        'ashar',
        1,
        source: 'catatan',
        date: '2026-09-02',
      );
      await d.customStatement(
        "INSERT INTO sholat_qadha_entries (prayer, count, source, date, created_at) "
        "VALUES ('ashar', -1, 'bayar', '2026-09-03', 0)",
      );
      await d.customStatement(
        'ALTER TABLE sholat_qadha_entries DROP COLUMN record_dates',
      );
      await d.customStatement(
        'ALTER TABLE ibadah_logs DROP COLUMN qadha_paid_on',
      );
      await d.customStatement('PRAGMA user_version = 12');
      await d.close();

      d = AppDatabase(NativeDatabase(file));
      addTearDown(d.close);
      expect(await d.ibadahDao.sholatQadhaRemaining(), {'ashar': 1});
      expect(
        await d.ibadahDao.paySholatQadha('ashar', 1, date: '2026-09-04'),
        1,
      );
      final log = await d.select(d.ibadahLogs).getSingle();
      expect((log.date, log.qadhaPaidOn), ('2026-09-02', '2026-09-04'));
    },
  );
}
