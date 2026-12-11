import 'dart:convert';

import 'package:drift/drift.dart';

import '../db/app_database.dart';
import 'hutang_sholat.dart';
import 'murajaah.dart';
import 'quran_index.dart';

/// Versi format berkas cadangan. Naikkan bila bentuknya berubah dan
/// tambahkan pembacaan versi lama di [BackupService.import] - berkas lama
/// harus tetap bisa dipulihkan.
const backupFormatVersion = 1;
// Nama lama aplikasi (Rindu Ramadan) - tetap, supaya cadangan lama bisa
// dipulihkan.
const _appId = 'rindu_ramadan';

class BackupException implements Exception {
  const BackupException(this.message);
  final String message;
  @override
  String toString() => message;
}

enum ImportMode {
  /// hapus semua data di perangkat, ganti dengan isi berkas
  replace,

  /// gabungkan: catatan yang sama diambil yang paling baru diperbarui
  merge,
}

class ImportResult {
  const ImportResult({
    required this.ibadahLogs,
    required this.quranLogs,
    required this.days,
  });

  /// Jumlah catatan ibadah & sesi baca yang ditambahkan/diperbarui.
  final int ibadahLogs;
  final int quranLogs;

  /// Jumlah hari berbeda yang punya catatan ibadah di berkas.
  final int days;
}

/// Ringkasan isi berkas cadangan, untuk ditampilkan sebelum memulihkan.
class BackupInfo {
  const BackupInfo({
    required this.exportedAt,
    required this.ibadahLogs,
    required this.quranLogs,
    required this.firstDate,
    required this.lastDate,
  });

  final DateTime? exportedAt;
  final int ibadahLogs;
  final int quranLogs;
  final String? firstDate;
  final String? lastDate;
}

/// Cadangan seluruh data tracker sebagai satu berkas JSON.
///
/// Item ibadah dirujuk lewat `key`-nya (bukan id) dan putaran khatam lewat
/// `ref` di dalam berkas, jadi berkas bisa dipulihkan ke perangkat lain yang
/// id-nya berbeda. Pengaturan kalender hijriah ikut disimpan di `settings`
/// (diisi & dibaca pemanggil).
class BackupService {
  BackupService(this.db);
  final AppDatabase db;

  /// Jumlah catatan ibadah & sesi baca di perangkat ini.
  Future<(int, int)> counts() async => (
    await db.ibadahLogs.count().getSingle(),
    await db.quranLogs.count().getSingle(),
  );

  Future<Map<String, Object?>> export({
    Map<String, Object?> settings = const {},
  }) => db.transaction(() async {
    final items = await db.select(db.ibadahItems).get();
    final keyOf = {for (final i in items) i.id: i.key};
    final logs = await db.select(db.ibadahLogs).get();
    final statuses = await db.select(db.dayStatuses).get();
    final recaps = await db.select(db.ramadanRecaps).get();
    final cycles = await db.select(db.quranCycles).get();
    final qlogs = await db.select(db.quranLogs).get();
    final notes = await db.select(db.quranNotes).get();
    final hafalan = await db.select(db.hafalanAyahs).get();
    final qadha = await db.ibadahDao.sholatQadhaEntriesAll();
    final reviews = await db.select(db.hafalanReviews).get();

    return {
      'app': _appId,
      'version': backupFormatVersion,
      'exportedAt': DateTime.now().toUtc().toIso8601String(),
      'settings': settings,
      'ibadahItems': [
        for (final i in items)
          {
            'key': i.key,
            'name': i.name,
            'kind': i.kind.name,
            'target': i.target,
            'scope': i.scope.name,
            'groupKey': i.groupKey,
            'active': i.active,
            'sort': i.sort,
            'builtIn': i.builtIn,
            if (i.weekdays != null) 'weekdays': i.weekdays,
          },
      ],
      'ibadahLogs': [
        for (final l in logs)
          {
            'date': l.date,
            'item': keyOf[l.itemId],
            'value': l.value,
            'note': l.note,
            'updatedAt': _iso(l.updatedAt),
            if (l.prayedAt != null) 'prayedAt': _iso(l.prayedAt!),
            if (l.place != null) 'place': l.place,
            if (l.jamaah != null) 'jamaah': l.jamaah,
            if (l.qadhaReason != null) 'qadhaReason': l.qadhaReason,
            if (l.qadhaPaidOn != null) 'qadhaPaidOn': l.qadhaPaidOn,
            if (l.qashar != null) 'qashar': l.qashar,
            if (l.jamak != null) 'jamak': l.jamak,
            if (l.jumat != null) 'jumat': l.jumat,
          },
      ],
      'dayStatuses': [
        for (final s in statuses)
          {
            'date': s.date,
            'excused': s.excused,
            'note': s.note,
            if (s.reason != null) 'reason': s.reason,
            'updatedAt': _iso(s.updatedAt),
          },
      ],
      'ramadanRecaps': [
        for (final r in recaps)
          {
            'hijriYear': r.hijriYear,
            'days': r.days,
            'fasted': r.fasted,
            'excused': r.excused,
            'manual': r.manual,
            'lockedAt': _iso(r.lockedAt),
          },
      ],
      'quranCycles': [
        for (final c in cycles)
          {
            'ref': c.id,
            'startedAt': _iso(c.startedAt),
            'finishedAt': c.finishedAt == null ? null : _iso(c.finishedAt!),
            'completed': c.completed,
            'targetDate': c.targetDate,
          },
      ],
      'quranLogs': [
        for (final l in qlogs)
          {
            'cycle': l.cycleId,
            'date': l.date,
            'fromAyah': l.fromAyah,
            'toAyah': l.toAyah,
            'createdAt': _iso(l.createdAt),
          },
      ],
      'hafalan': [
        for (final h in hafalan) {'ayah': h.ayah, 'at': _iso(h.memorizedAt)},
      ],
      'hafalanReviews': [
        for (final r in reviews)
          {
            'start': r.startAyah,
            'end': r.endAyah,
            'stage': r.stage,
            'due': r.dueDate,
            'last': r.lastDate,
            'lapses': r.lapses,
            'createdAt': _iso(r.createdAt),
          },
      ],
      'sholatQadha': [
        for (final e in qadha)
          {
            'prayer': e.prayer,
            'count': e.count,
            'source': e.source,
            'date': e.date,
            'note': e.note,
            if (e.recordDates != null) 'recordDates': e.recordDates,
            'createdAt': _iso(e.createdAt),
          },
      ],
      'quranNotes': [
        for (final n in notes)
          {
            'fromAyah': n.fromAyah,
            'toAyah': n.toAyah,
            'body': n.body,
            'createdAt': _iso(n.createdAt),
            'updatedAt': _iso(n.updatedAt),
          },
      ],
    };
  });

  String exportText(Map<String, Object?> data) =>
      const JsonEncoder.withIndent(' ').convert(data);

  /// Baca & periksa berkas; melempar [BackupException] bila bukan berkas
  /// cadangan aplikasi ini atau versinya lebih baru.
  static Map<String, dynamic> decode(String text) {
    final Object? raw;
    try {
      raw = jsonDecode(text);
    } on FormatException {
      throw const BackupException('Berkas bukan cadangan yang valid (JSON).');
    }
    if (raw is! Map<String, dynamic> || raw['app'] != _appId) {
      throw const BackupException('Berkas ini bukan cadangan Bilal+.');
    }
    final version = raw['version'];
    if (version is! int || version < 1) {
      throw const BackupException('Versi berkas cadangan tidak dikenal.');
    }
    if (version > backupFormatVersion) {
      throw const BackupException(
        'Berkas dibuat oleh versi aplikasi yang lebih baru - perbarui '
        'aplikasi dulu.',
      );
    }
    return raw;
  }

  static BackupInfo info(Map<String, dynamic> data) {
    final logs = _list(data, 'ibadahLogs');
    final qlogs = _list(data, 'quranLogs');
    final dates = <String>[
      for (final l in logs) l['date'] as String,
      for (final l in qlogs) l['date'] as String,
    ]..sort();
    return BackupInfo(
      exportedAt: DateTime.tryParse(data['exportedAt']?.toString() ?? ''),
      ibadahLogs: logs.length,
      quranLogs: qlogs.length,
      firstDate: dates.isEmpty ? null : dates.first,
      lastDate: dates.isEmpty ? null : dates.last,
    );
  }

  /// Pulihkan [data] (hasil [decode]). Semuanya dalam satu transaksi: bila
  /// berkasnya rusak di tengah jalan, data di perangkat tidak berubah.
  Future<ImportResult> import(
    Map<String, dynamic> data, {
    required ImportMode mode,
  }) => db.transaction(() => _import(data, mode));

  Future<ImportResult> _import(
    Map<String, dynamic> data,
    ImportMode mode,
  ) async {
    final replace = mode == ImportMode.replace;
    try {
      if (replace) {
        await db.delete(db.quranNotes).go();
        await db.delete(db.hafalanAyahs).go();
        await db.delete(db.sholatQadhaEntries).go();
        await db.delete(db.hafalanReviews).go();
        await db.delete(db.quranLogs).go();
        await db.delete(db.quranCycles).go();
        await db.delete(db.ibadahLogs).go();
        await db.delete(db.dayStatuses).go();
        await db.delete(db.ramadanRecaps).go();
        await db.delete(db.ibadahItems).go();
      }

      // --- item ibadah: dicocokkan lewat key ---
      for (final i in _list(data, 'ibadahItems')) {
        final companion = IbadahItemsCompanion.insert(
          key: i['key'] as String,
          name: i['name'] as String,
          kind: IbadahKind.values.byName(i['kind'] as String),
          scope: IbadahScope.values.byName(i['scope'] as String),
          target: Value(i['target'] as int),
          groupKey: Value(i['groupKey'] as String?),
          active: Value(i['active'] as bool),
          sort: Value(i['sort'] as int),
          builtIn: Value(i['builtIn'] as bool),
          weekdays: Value(normalizeWeekdays(i['weekdays'] as int?)),
        );
        // gabung: pengaturan item di perangkat ini yang dipakai
        await db
            .into(db.ibadahItems)
            .insert(
              companion,
              mode: replace ? InsertMode.insert : InsertMode.insertOrIgnore,
            );
      }
      // item bawaan yang tidak ada di berkas (versi lama) tetap tersedia
      await db.batch(
        (b) => b.insertAll(
          db.ibadahItems,
          defaultIbadahItems,
          mode: InsertMode.insertOrIgnore,
        ),
      );
      final items = await db.select(db.ibadahItems).get();
      final idOf = {for (final i in items) i.key: i.id};

      // --- catatan ibadah: yang lebih baru menang ---
      var ibadahCount = 0;
      final days = <String>{};
      for (final l in _list(data, 'ibadahLogs')) {
        final itemId = idOf[l['item']];
        if (itemId == null) continue; // item tidak dikenal
        final date = l['date'] as String;
        final updatedAt = _date(l['updatedAt']);
        days.add(date);
        if (!replace) {
          final local =
              await (db.select(db.ibadahLogs)..where(
                    (x) => x.date.equals(date) & x.itemId.equals(itemId),
                  ))
                  .getSingleOrNull();
          if (local != null && !local.updatedAt.isBefore(updatedAt)) continue;
        }
        await db
            .into(db.ibadahLogs)
            .insertOnConflictUpdate(
              IbadahLogsCompanion.insert(
                date: date,
                itemId: itemId,
                value: l['value'] as int,
                note: Value(l['note'] as String?),
                updatedAt: updatedAt,
                // opsional: berkas dari versi sebelum pencatatan jam sholat
                prayedAt: Value(
                  l['prayedAt'] == null ? null : _date(l['prayedAt']),
                ),
                place: Value(l['place'] as String?),
                jamaah: Value(l['jamaah'] as bool?),
                qadhaReason: Value(l['qadhaReason'] as String?),
                qadhaPaidOn: Value(l['qadhaPaidOn'] as String?),
                qashar: Value(l['qashar'] as bool?),
                jamak: Value(l['jamak'] as bool?),
                jumat: Value(l['jumat'] as bool?),
              ),
            );
        ibadahCount++;
      }

      for (final s in _list(data, 'dayStatuses')) {
        final date = s['date'] as String;
        final updatedAt = _date(s['updatedAt']);
        if (!replace) {
          final local = await (db.select(
            db.dayStatuses,
          )..where((x) => x.date.equals(date))).getSingleOrNull();
          if (local != null && !local.updatedAt.isBefore(updatedAt)) continue;
        }
        await db
            .into(db.dayStatuses)
            .insertOnConflictUpdate(
              DayStatusesCompanion.insert(
                date: date,
                excused: Value(s['excused'] as bool),
                note: Value(s['note'] as String?),
                reason: Value(s['reason'] as String?),
                updatedAt: updatedAt,
              ),
            );
      }

      for (final r in _list(data, 'ramadanRecaps')) {
        final year = r['hijriYear'] as int;
        final lockedAt = _date(r['lockedAt']);
        if (!replace) {
          final local = await (db.select(
            db.ramadanRecaps,
          )..where((x) => x.hijriYear.equals(year))).getSingleOrNull();
          if (local != null && !local.lockedAt.isBefore(lockedAt)) continue;
        }
        await db
            .into(db.ramadanRecaps)
            .insertOnConflictUpdate(
              RamadanRecapsCompanion.insert(
                hijriYear: Value(year),
                days: r['days'] as int,
                fasted: r['fasted'] as int,
                excused: r['excused'] as int,
                manual: Value(r['manual'] as bool? ?? false),
                lockedAt: lockedAt,
              ),
            );
      }

      final quranCount = await _importQuran(data, replace: replace);
      await _importNotes(data);
      // hafalan: gabung (berkas lama tanpa hafalan dilewati)
      for (final h in _list(data, 'hafalan')) {
        final ayah = h['ayah'] as int;
        if (ayah < 1 || ayah > totalAyahs) continue;
        await db
            .into(db.hafalanAyahs)
            .insert(
              HafalanAyahsCompanion.insert(
                ayah: Value(ayah),
                memorizedAt: _date(h['at']),
              ),
              mode: InsertMode.insertOrIgnore,
            );
      }

      // muraja'ah: satu jadwal per rentang (tidak ganda); yang diulang
      // terakhir menang (berkas lama tanpa muraja'ah dilewati)
      final haveReviews = {
        for (final r in await db.select(db.hafalanReviews).get())
          (r.startAyah, r.endAyah): r,
      };
      for (final r in _list(data, 'hafalanReviews')) {
        final start = r['start'] as int, end = r['end'] as int;
        if (start < 1 || end > totalAyahs || start > end) continue;
        final stage = (r['stage'] as int).clamp(
          0,
          murajaahIntervals.length - 1,
        );
        final last = r['last'] as String?;
        final mine = haveReviews[(start, end)];
        if (mine == null) {
          await db
              .into(db.hafalanReviews)
              .insert(
                HafalanReviewsCompanion.insert(
                  startAyah: start,
                  endAyah: end,
                  stage: Value(stage),
                  dueDate: r['due'] as String,
                  lastDate: Value(last),
                  lapses: Value(r['lapses'] as int? ?? 0),
                  createdAt: _date(r['createdAt']),
                ),
              );
        } else if (last != null && last.compareTo(mine.lastDate ?? '') > 0) {
          await (db.update(
            db.hafalanReviews,
          )..where((x) => x.id.equals(mine.id))).write(
            HafalanReviewsCompanion(
              stage: Value(stage),
              dueDate: Value(r['due'] as String),
              lastDate: Value(last),
              lapses: Value(r['lapses'] as int? ?? 0),
            ),
          );
        }
      }

      // Pertahankan jumlah entri identik (mis. bayar dua kali dalam sedetik)
      // sambil mencegah penggandaan saat berkas yang sama digabung ulang.
      final have = <String, int>{};
      for (final e in await db.select(db.sholatQadhaEntries).get()) {
        final sig =
            '${e.prayer}|${e.count}|${e.source}|${e.date}|${e.note}|'
            '${_iso(e.createdAt)}|${e.recordDates}';
        have.update(sig, (n) => n + 1, ifAbsent: () => 1);
      }
      for (final e in _list(data, 'sholatQadha')) {
        final prayer = e['prayer'] as String;
        final count = e['count'] as int;
        if (!hutangPrayers.contains(prayer) || count == 0) continue;
        final createdAt = _date(e['createdAt']);
        final recordDates = (e['recordDates'] as List?)?.cast<String>();
        final sig =
            '$prayer|$count|${e['source']}|${e['date']}|${e['note']}|'
            '${_iso(createdAt)}|$recordDates';
        final matches = have[sig] ?? 0;
        if (matches > 0) {
          have[sig] = matches - 1;
          continue;
        }
        await db
            .into(db.sholatQadhaEntries)
            .insert(
              SholatQadhaEntriesCompanion.insert(
                prayer: prayer,
                count: count,
                source: e['source'] as String,
                date: Value(e['date'] as String?),
                note: Value(e['note'] as String?),
                recordDates: Value(recordDates),
                createdAt: createdAt,
              ),
            );
      }

      return ImportResult(
        ibadahLogs: ibadahCount,
        quranLogs: quranCount,
        days: days.length,
      );
    } on BackupException {
      rethrow;
    } catch (e) {
      // tipe/bentuk tak terduga: batalkan seluruh transaksi
      throw BackupException('Isi berkas cadangan rusak ($e).');
    }
  }

  /// Catatan ayat dicocokkan lewat (rentang ayat, waktu dibuat); yang sama
  /// diambil yang paling baru diperbarui. Berkas lama tanpa catatan: dilewati.
  Future<void> _importNotes(Map<String, dynamic> data) async {
    for (final n in _list(data, 'quranNotes')) {
      final from = n['fromAyah'] as int, to = n['toAyah'] as int;
      if (from < 1 || to > totalAyahs || from > to) {
        throw const BackupException('Rentang ayat catatan tidak valid.');
      }
      final created = _date(n['createdAt']);
      final updated = _date(n['updatedAt']);
      final existing =
          await (db.select(db.quranNotes)..where(
                (x) =>
                    x.fromAyah.equals(from) &
                    x.toAyah.equals(to) &
                    x.createdAt.equals(created),
              ))
              .getSingleOrNull();
      if (existing == null) {
        await db
            .into(db.quranNotes)
            .insert(
              QuranNotesCompanion.insert(
                fromAyah: from,
                toAyah: to,
                body: n['body'] as String,
                createdAt: created,
                updatedAt: updated,
              ),
            );
      } else if (updated.isAfter(existing.updatedAt)) {
        await (db.update(
          db.quranNotes,
        )..where((x) => x.id.equals(existing.id))).write(
          QuranNotesCompanion(
            body: Value(n['body'] as String),
            updatedAt: Value(updated),
          ),
        );
      }
    }
  }

  /// Putaran khatam dicocokkan lewat waktu mulainya; sesi baca lewat
  /// (putaran, waktu dicatat, ayat akhir). Sesudah digabung, hanya putaran
  /// terbaru yang dibiarkan terbuka.
  Future<int> _importQuran(
    Map<String, dynamic> data, {
    required bool replace,
  }) async {
    final cycleIdOf = <Object?, int>{};
    for (final c in _list(data, 'quranCycles')) {
      final startedAt = _date(c['startedAt']);
      final existing = replace
          ? null
          : await (db.select(
              db.quranCycles,
            )..where((x) => x.startedAt.equals(startedAt))).getSingleOrNull();
      if (existing != null) {
        cycleIdOf[c['ref']] = existing.id;
        continue;
      }
      final finishedAt = c['finishedAt'];
      cycleIdOf[c['ref']] = await db
          .into(db.quranCycles)
          .insert(
            QuranCyclesCompanion.insert(
              startedAt: startedAt,
              finishedAt: Value(finishedAt == null ? null : _date(finishedAt)),
              completed: Value(c['completed'] as bool),
              targetDate: Value(c['targetDate'] as String?),
            ),
          );
    }

    var count = 0;
    for (final l in _list(data, 'quranLogs')) {
      final cycleId = cycleIdOf[l['cycle']];
      if (cycleId == null) continue;
      final createdAt = _date(l['createdAt']);
      final toAyah = l['toAyah'] as int;
      if (!replace) {
        final dup =
            await (db.select(db.quranLogs)..where(
                  (x) =>
                      x.cycleId.equals(cycleId) &
                      x.createdAt.equals(createdAt) &
                      x.toAyah.equals(toAyah),
                ))
                .get();
        if (dup.isNotEmpty) continue;
      }
      await db
          .into(db.quranLogs)
          .insert(
            QuranLogsCompanion.insert(
              cycleId: cycleId,
              date: l['date'] as String,
              fromAyah: l['fromAyah'] as int,
              toAyah: toAyah,
              createdAt: createdAt,
            ),
          );
      count++;
    }

    // hanya satu putaran yang boleh terbuka: yang dimulai paling akhir
    final open =
        await (db.select(db.quranCycles)
              ..where((c) => c.finishedAt.isNull())
              ..orderBy([(c) => OrderingTerm.desc(c.startedAt)]))
            .get();
    for (final c in open.skip(1)) {
      await (db.update(db.quranCycles)..where((x) => x.id.equals(c.id))).write(
        QuranCyclesCompanion(finishedAt: Value(open.first.startedAt)),
      );
    }
    return count;
  }
}

String _iso(DateTime d) => d.toUtc().toIso8601String();

DateTime _date(Object? v) {
  final d = DateTime.tryParse(v?.toString() ?? '');
  if (d == null) throw BackupException('Tanggal "$v" tidak valid.');
  return d.toLocal();
}

List<Map<String, dynamic>> _list(Map<String, dynamic> data, String key) {
  final v = data[key];
  if (v == null) return const [];
  if (v is! List) throw BackupException('Bagian "$key" rusak.');
  return v.cast<Map<String, dynamic>>();
}
