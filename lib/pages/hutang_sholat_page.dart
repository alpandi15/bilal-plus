import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../db/app_database.dart';
import '../db/app_database_scope.dart';
import '../services/hutang_sholat.dart';
import '../services/prayer_calculator.dart' as calc;
import '../services/user_location_scope.dart';
import '../utils/date_key.dart';
import '../widgets/ibadah/sholat_dalil_sheet.dart';
import '../widgets/report/insight_widgets.dart' show longDate;
import '../widgets/sub_header.dart';
import 'ibadah_page.dart';

const _amber = Color(0xFFB45309);
const _stone = Color(0xFF44403C);
const _muted = Color(0xFF78716C);
const _line = Color(0xFFF1E4CF);
const _teal = Color(0xFF0F766E);

/// Sisa hutang tiap waktu, pembayaran qadha, dan riwayat catatan asal.
class HutangSholatPage extends StatefulWidget {
  const HutangSholatPage({super.key});

  @override
  State<HutangSholatPage> createState() => _HutangSholatPageState();
}

class _HutangSholatPageState extends State<HutangSholatPage> {
  IbadahDao? _dao;
  Stream<List<SholatQadhaEntry>>? _entries;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final dao = AppDatabaseScope.of(context).ibadahDao;
    if (_dao == dao) return;
    _dao = dao;
    _entries = dao.watchSholatQadha();
  }

  @override
  Widget build(BuildContext context) {
    final location = UserLocationScope.of(context).location;
    final today = dateKey(
      calc.todayInZone(calc.timezoneFromLongitude(location.long)),
    );
    return Scaffold(
      backgroundColor: const Color(0xFFFFFAF3),
      body: Column(
        children: [
          SubHeader(
            title: 'Hutang Sholat',
            subtitle: 'Sisa, pembayaran, dan riwayat qadha',
            trailing: IconButton(
              tooltip: 'Tentang hutang sholat',
              onPressed: () => showHutangSholatSheet(context),
              icon: const Icon(Icons.info_outline_rounded, color: _amber),
            ),
          ),
          Expanded(
            child: StreamBuilder<List<SholatQadhaEntry>>(
              stream: _entries,
              builder: (context, snap) {
                if (snap.hasError) {
                  return const Center(
                    child: Text('Riwayat qadha gagal dimuat.'),
                  );
                }
                if (!snap.hasData) {
                  return const Center(child: CircularProgressIndicator());
                }
                final entries = snap.data ?? const <SholatQadhaEntry>[];
                final debt = sholatDebt(entries, today: today);
                return ListView(
                  padding: EdgeInsets.fromLTRB(
                    16,
                    16,
                    16,
                    24 + MediaQuery.paddingOf(context).bottom,
                  ),
                  children: [
                    Center(
                      child: ConstrainedBox(
                        constraints: const BoxConstraints(maxWidth: 520),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            _Summary(debt: debt),
                            const SizedBox(height: 14),
                            _Actions(today: today),
                            const SizedBox(height: 14),
                            _PrayerRows(debt: debt, today: today),
                            if (entries.isNotEmpty) ...[
                              const SizedBox(height: 18),
                              _History(entries: entries),
                            ],
                          ],
                        ),
                      ),
                    ),
                  ],
                );
              },
            ),
          ),
        ],
      ),
    );
  }
}

class _Summary extends StatelessWidget {
  const _Summary({required this.debt});
  final SholatDebt debt;

  @override
  Widget build(BuildContext context) {
    final eta = debt.daysToSettle;
    return Container(
      padding: const EdgeInsets.all(20),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(24),
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: debt.settled
              ? const [Color(0xFF0F766E), Color(0xFF064E3B)]
              : const [Color(0xFFB45309), Color(0xFF7C2D12)],
        ),
      ),
      child: debt.isEmpty
          ? const Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  'Belum ada hutang tercatat',
                  style: TextStyle(
                    fontSize: 18,
                    fontWeight: FontWeight.w800,
                    color: Colors.white,
                  ),
                ),
                SizedBox(height: 6),
                Text(
                  'Bila ada sholat yang ingin kamu qadha, tambahkan di bawah '
                  'lalu cicil - alhamdulillah, pintu taubat selalu terbuka.',
                  style: TextStyle(
                    fontSize: 12.5,
                    height: 1.45,
                    color: Color(0xFFFDE7C4),
                  ),
                ),
              ],
            )
          : Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  debt.settled ? 'LUNAS, ALHAMDULILLAH' : 'SISA HUTANG',
                  style: const TextStyle(
                    fontSize: 10,
                    fontWeight: FontWeight.w800,
                    letterSpacing: 1.8,
                    color: Color(0xFFFDE7C4),
                  ),
                ),
                const SizedBox(height: 4),
                Row(
                  crossAxisAlignment: CrossAxisAlignment.baseline,
                  textBaseline: TextBaseline.alphabetic,
                  children: [
                    Text(
                      '${debt.left}',
                      style: const TextStyle(
                        fontSize: 44,
                        fontWeight: FontWeight.w800,
                        color: Colors.white,
                      ),
                    ),
                    const SizedBox(width: 8),
                    const Text(
                      'sholat',
                      style: TextStyle(fontSize: 15, color: Color(0xFFFDE7C4)),
                    ),
                  ],
                ),
                const SizedBox(height: 10),
                ClipRRect(
                  borderRadius: BorderRadius.circular(99),
                  child: LinearProgressIndicator(
                    value: debt.fraction,
                    minHeight: 8,
                    backgroundColor: const Color(0x33FFFFFF),
                    valueColor: const AlwaysStoppedAnimation(Colors.white),
                  ),
                ),
                const SizedBox(height: 8),
                Text(
                  '${debt.paid} dari ${debt.added} sudah dibayar '
                  '(${(debt.fraction * 100).floor()}%)'
                  '${eta == null ? '' : ' · perkiraan lunas $eta hari lagi '
                            'bila kecepatanmu bertahan'}',
                  style: const TextStyle(
                    fontSize: 12,
                    height: 1.4,
                    color: Color(0xFFFDE7C4),
                  ),
                ),
              ],
            ),
    );
  }
}

class _PrayerRows extends StatelessWidget {
  const _PrayerRows({required this.debt, required this.today});
  final SholatDebt debt;
  final String today;

  Future<void> _pay(BuildContext context, String prayer) async {
    final dao = AppDatabaseScope.of(context).ibadahDao;
    final name = hutangPrayerNames[prayer]!;
    final left = debt.remaining[prayer] ?? 0;
    final count = await showDialog<int>(
      context: context,
      builder: (_) => _PaymentDialog(prayer: name, remaining: left),
    );
    if (count == null || !context.mounted) return;
    final messenger = ScaffoldMessenger.of(context);
    final paid = await dao.paySholatQadha(prayer, count, date: today);
    if (!messenger.mounted) return;
    messenger
      ..hideCurrentSnackBar()
      ..showSnackBar(
        SnackBar(
          content: Text(
            paid == 0
                ? 'Hutang $name sudah lunas.'
                : '$paid qadha $name tercatat.',
          ),
        ),
      );
  }

  @override
  Widget build(BuildContext context) {
    return Container(
      decoration: BoxDecoration(
        color: Colors.white,
        borderRadius: BorderRadius.circular(20),
        border: Border.all(color: _line),
      ),
      child: Column(
        children: [
          for (final (i, p) in hutangPrayers.indexed) ...[
            if (i > 0) const Divider(height: 1, color: _line),
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 6, 8, 6),
              child: Row(
                children: [
                  Expanded(
                    child: Text(
                      hutangPrayerNames[p]!,
                      style: const TextStyle(
                        fontSize: 15,
                        fontWeight: FontWeight.w700,
                        color: _stone,
                      ),
                    ),
                  ),
                  Text(
                    '${debt.remaining[p]}',
                    style: TextStyle(
                      fontSize: 18,
                      fontWeight: FontWeight.w800,
                      color: (debt.remaining[p] ?? 0) > 0 ? _amber : _muted,
                    ),
                  ),
                  const SizedBox(width: 8),
                  TextButton(
                    style: TextButton.styleFrom(foregroundColor: _teal),
                    onPressed: (debt.remaining[p] ?? 0) == 0
                        ? null
                        : () => _pay(context, p),
                    child: const Text('Bayar qadha'),
                  ),
                ],
              ),
            ),
          ],
        ],
      ),
    );
  }
}

class _PaymentDialog extends StatefulWidget {
  const _PaymentDialog({required this.prayer, required this.remaining});

  final String prayer;
  final int remaining;

  @override
  State<_PaymentDialog> createState() => _PaymentDialogState();
}

class _PaymentDialogState extends State<_PaymentDialog> {
  int? _count = 1;

  @override
  Widget build(BuildContext context) {
    final count = _count;
    final valid = count != null && count > 0 && count <= widget.remaining;
    return AlertDialog(
      title: Text('Bayar qadha ${widget.prayer}'),
      scrollable: true,
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            'Sisa ${widget.remaining}. Catatan dari tanggal paling lama diisi lebih dulu.',
          ),
          if (widget.remaining > 1) ...[
            const SizedBox(height: 12),
            TextFormField(
              initialValue: '1',
              decoration: InputDecoration(
                labelText: 'Jumlah yang sudah diqadha',
                errorText: valid ? null : 'Masukkan 1–${widget.remaining}',
              ),
              keyboardType: TextInputType.number,
              inputFormatters: [FilteringTextInputFormatter.digitsOnly],
              onChanged: (value) =>
                  setState(() => _count = int.tryParse(value)),
            ),
          ],
        ],
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('Batal'),
        ),
        FilledButton(
          onPressed: valid ? () => Navigator.pop(context, count) : null,
          child: const Text('Catat pembayaran'),
        ),
      ],
    );
  }
}

class _Actions extends StatelessWidget {
  const _Actions({required this.today});
  final String today;

  @override
  Widget build(BuildContext context) => Row(
    children: [
      Expanded(
        child: FilledButton.icon(
          style: FilledButton.styleFrom(backgroundColor: _amber),
          onPressed: () => _addSheet(context),
          icon: const Icon(Icons.add_rounded),
          label: const Text('Tambah hutang'),
        ),
      ),
      const SizedBox(width: 10),
      Expanded(
        child: OutlinedButton.icon(
          style: OutlinedButton.styleFrom(foregroundColor: _amber),
          onPressed: () => _fromRecords(context),
          icon: const Icon(Icons.fact_check_outlined),
          label: const Text('Dari catatan'),
        ),
      ),
    ],
  );

  Future<void> _addSheet(BuildContext context) async {
    final db = AppDatabaseScope.of(context);
    final result = await showModalBottomSheet<(String?, int)>(
      context: context,
      isScrollControlled: true,
      showDragHandle: true,
      backgroundColor: const Color(0xFFFFFAF3),
      builder: (_) => const _AddSheet(),
    );
    if (result == null || result.$2 <= 0) return;
    final (prayer, n) = result;
    await db.transaction(() async {
      for (final p in prayer == null ? hutangPrayers : [prayer]) {
        await db.ibadahDao.addSholatQadha(p, n);
      }
    });
  }

  Future<void> _fromRecords(BuildContext context) async {
    final db = AppDatabaseScope.of(context);
    final to = dateKey(parseDateKey(today).subtract(const Duration(days: 1)));
    final from = dateKey(
      parseDateKey(today).subtract(const Duration(days: 60)),
    );
    final data = await db.ibadahDao.loadRange(from, to);
    final entries = await db.ibadahDao.sholatQadhaEntriesAll();
    final already = {
      for (final e in entries)
        if (e.source == 'catatan' && e.date != null) '${e.date}|${e.prayer}',
    };
    final missed = missedFromRecords(data, today: today, already: already);
    if (!context.mounted) return;
    final picked = await showModalBottomSheet<List<MissedPrayer>>(
      context: context,
      isScrollControlled: true,
      showDragHandle: true,
      backgroundColor: const Color(0xFFFFFAF3),
      builder: (_) => _MissedSheet(missed: missed),
    );
    if (picked == null) return;
    final added = await db.transaction(() async {
      var added = 0;
      for (final m in picked) {
        if (await db.ibadahDao.addSholatQadha(
          m.prayer,
          1,
          source: 'catatan',
          date: m.date,
        )) {
          added++;
        }
      }
      return added;
    });
    if (!context.mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(
          added == 0
              ? 'Catatan yang dipilih sudah tercatat.'
              : '$added hutang ditambahkan dari catatan.',
        ),
      ),
    );
  }
}

class _AddSheet extends StatefulWidget {
  const _AddSheet();

  @override
  State<_AddSheet> createState() => _AddSheetState();
}

class _AddSheetState extends State<_AddSheet> {
  String? _prayer; // null = semua waktu
  int _count = 1;

  @override
  Widget build(BuildContext context) => Padding(
    padding: EdgeInsets.fromLTRB(
      20,
      0,
      20,
      20 + MediaQuery.viewInsetsOf(context).bottom,
    ),
    child: Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        const Text(
          'Tambah hutang',
          style: TextStyle(
            fontSize: 18,
            fontWeight: FontWeight.w800,
            color: _stone,
          ),
        ),
        const SizedBox(height: 4),
        const Text(
          'Boleh perkiraan kasar; bisa dikoreksi lewat riwayat.',
          style: TextStyle(fontSize: 12, color: _muted),
        ),
        const SizedBox(height: 14),
        Wrap(
          spacing: 8,
          runSpacing: 4,
          children: [
            ChoiceChip(
              label: const Text('Semua waktu'),
              selected: _prayer == null,
              onSelected: (_) => setState(() => _prayer = null),
            ),
            for (final p in hutangPrayers)
              ChoiceChip(
                label: Text(hutangPrayerNames[p]!),
                selected: _prayer == p,
                onSelected: (_) => setState(() => _prayer = p),
              ),
          ],
        ),
        const SizedBox(height: 14),
        Row(
          children: [
            IconButton.filledTonal(
              onPressed: _count > 1 ? () => setState(() => _count--) : null,
              icon: const Icon(Icons.remove_rounded),
            ),
            Expanded(
              child: Column(
                children: [
                  Text(
                    '$_count',
                    style: const TextStyle(
                      fontSize: 28,
                      fontWeight: FontWeight.w800,
                      color: _stone,
                    ),
                  ),
                  Text(
                    _prayer == null ? 'hari (tiap waktu)' : 'kali sholat',
                    style: const TextStyle(fontSize: 12, color: _muted),
                  ),
                ],
              ),
            ),
            IconButton.filledTonal(
              onPressed: () => setState(() => _count++),
              icon: const Icon(Icons.add_rounded),
            ),
          ],
        ),
        const SizedBox(height: 6),
        Wrap(
          alignment: WrapAlignment.center,
          spacing: 8,
          children: [
            for (final n in const [5, 10, 30, 100])
              ActionChip(
                label: Text('+$n'),
                onPressed: () => setState(() => _count += n),
              ),
          ],
        ),
        const SizedBox(height: 16),
        SizedBox(
          width: double.infinity,
          child: FilledButton(
            style: FilledButton.styleFrom(backgroundColor: _amber),
            onPressed: () => Navigator.of(context).pop((_prayer, _count)),
            child: Text(
              _prayer == null
                  ? 'Tambah $_count hari (${_count * 5} sholat)'
                  : 'Tambah $_count ${hutangPrayerNames[_prayer]}',
            ),
          ),
        ),
      ],
    ),
  );
}

class _MissedSheet extends StatefulWidget {
  const _MissedSheet({required this.missed});
  final List<MissedPrayer> missed;

  @override
  State<_MissedSheet> createState() => _MissedSheetState();
}

class _MissedSheetState extends State<_MissedSheet> {
  final _picked = <MissedPrayer>{};

  @override
  Widget build(BuildContext context) {
    final m = widget.missed;
    return DraggableScrollableSheet(
      expand: false,
      initialChildSize: 0.8,
      maxChildSize: 0.95,
      builder: (context, scroll) => Column(
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(20, 0, 20, 8),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text(
                  'Dari catatan',
                  style: TextStyle(
                    fontSize: 18,
                    fontWeight: FontWeight.w800,
                    color: _stone,
                  ),
                ),
                const SizedBox(height: 4),
                Text(
                  m.isEmpty
                      ? 'Tidak ada sholat yang belum tercatat dalam 60 hari '
                            'terakhir (hari berhalangan dilewati).'
                      : 'Sholat yang belum tercatat dalam 60 hari terakhir. '
                            'Pilih yang memang terlewat. Saat dibayar, '
                            'tanggal asalnya otomatis ditandai sudah diqadha.',
                  style: const TextStyle(
                    fontSize: 12,
                    height: 1.4,
                    color: _muted,
                  ),
                ),
              ],
            ),
          ),
          Expanded(
            child: ListView.builder(
              controller: scroll,
              itemCount: m.length,
              itemBuilder: (context, index) {
                final x = m[m.length - 1 - index];
                return CheckboxListTile(
                  dense: true,
                  activeColor: _amber,
                  value: _picked.contains(x),
                  onChanged: (v) => setState(
                    () => v == true ? _picked.add(x) : _picked.remove(x),
                  ),
                  title: Text(
                    '${hutangPrayerNames[x.prayer]} · ${longDate(x.date)}',
                  ),
                );
              },
            ),
          ),
          if (m.isNotEmpty)
            SafeArea(
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: Wrap(
                  alignment: WrapAlignment.end,
                  spacing: 8,
                  children: [
                    TextButton(
                      onPressed: () => setState(() {
                        _picked.length == m.length
                            ? _picked.clear()
                            : _picked.addAll(m);
                      }),
                      child: Text(
                        _picked.length == m.length
                            ? 'Kosongkan'
                            : 'Pilih semua',
                      ),
                    ),
                    FilledButton(
                      style: FilledButton.styleFrom(backgroundColor: _amber),
                      onPressed: _picked.isEmpty
                          ? null
                          : () => Navigator.of(context).pop(_picked.toList()),
                      child: Text('Tambahkan ${_picked.length}'),
                    ),
                  ],
                ),
              ),
            ),
        ],
      ),
    );
  }
}

class _History extends StatefulWidget {
  const _History({required this.entries});
  final List<SholatQadhaEntry> entries;

  @override
  State<_History> createState() => _HistoryState();
}

class _HistoryState extends State<_History> {
  int _limit = 30;

  String _label(SholatQadhaEntry e) {
    final name = hutangPrayerNames[e.prayer] ?? e.prayer;
    final n = e.count.abs();
    return switch (e.source) {
      'bayar' => '$n qadha $name dibayar',
      'catatan' => '+$n $name dari catatan',
      _ => '+$n $name manual',
    };
  }

  Future<void> _openRecord(SholatQadhaEntry e) async {
    final dates = e.source == 'catatan'
        ? [if (e.date case final date?) date]
        : e.recordDates ?? const <String>[];
    if (dates.isEmpty) return;
    final date = dates.length == 1
        ? dates.single
        : await showModalBottomSheet<String>(
            context: context,
            showDragHandle: true,
            builder: (context) => SafeArea(
              child: ListView.builder(
                itemCount: dates.length,
                itemBuilder: (context, i) => ListTile(
                  leading: const Icon(Icons.event_note_outlined),
                  title: Text(longDate(dates[i])),
                  trailing: const Icon(Icons.chevron_right_rounded),
                  onTap: () => Navigator.pop(context, dates[i]),
                ),
              ),
            ),
          );
    if (date == null || !mounted) return;
    await Navigator.of(context).push(
      MaterialPageRoute<void>(builder: (_) => IbadahPage(initialDate: date)),
    );
  }

  Future<void> _undo(SholatQadhaEntry entry) async {
    final dao = AppDatabaseScope.of(context).ibadahDao;
    final paid = entry.count < 0;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text(paid ? 'Batalkan pembayaran?' : 'Hapus penambahan hutang?'),
        content: Text(
          paid && (entry.recordDates?.isNotEmpty ?? false)
              ? 'Hutang kembali terbuka dan tanda qadha otomatis di tanggal asal dihapus.'
              : _label(entry),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('Kembali'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: Text(paid ? 'Batalkan bayar' : 'Hapus hutang'),
          ),
        ],
      ),
    );
    if (confirmed != true) return;
    final removed = await dao.deleteSholatQadha(entry.id);
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(
          removed
              ? paid
                    ? 'Pembayaran dibatalkan.'
                    : 'Hutang dihapus.'
              : 'Hutang sudah dibayar. Batalkan pembayarannya dulu.',
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final shown = widget.entries.take(_limit);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        const Padding(
          padding: EdgeInsets.only(left: 4, bottom: 8),
          child: Text(
            'RIWAYAT',
            style: TextStyle(
              fontSize: 11,
              fontWeight: FontWeight.w800,
              letterSpacing: 1.6,
              color: _muted,
            ),
          ),
        ),
        Container(
          decoration: BoxDecoration(
            color: Colors.white,
            borderRadius: BorderRadius.circular(20),
            border: Border.all(color: _line),
          ),
          child: Column(
            children: [
              for (final (i, e) in shown.indexed) ...[
                if (i > 0) const Divider(height: 1, color: _line),
                ListTile(
                  dense: true,
                  onTap:
                      e.source == 'catatan' ||
                          (e.recordDates?.isNotEmpty ?? false)
                      ? () => _openRecord(e)
                      : null,
                  title: Text(
                    _label(e),
                    style: TextStyle(
                      fontSize: 13,
                      fontWeight: FontWeight.w600,
                      color: e.count < 0 ? _teal : _stone,
                    ),
                  ),
                  subtitle: Text(
                    '${longDate(e.date ?? dateKey(e.createdAt))}'
                    '${(e.recordDates?.isNotEmpty ?? false) ? ' · ${e.recordDates!.length} catatan asal' : ''}',
                    style: const TextStyle(fontSize: 11, color: _muted),
                  ),
                  trailing: IconButton(
                    tooltip: e.count < 0
                        ? 'Batalkan pembayaran'
                        : 'Hapus penambahan',
                    icon: const Icon(Icons.undo_rounded, size: 20),
                    onPressed: () => _undo(e),
                  ),
                ),
              ],
            ],
          ),
        ),
        if (widget.entries.length > _limit)
          Center(
            child: TextButton(
              onPressed: () => setState(() => _limit += 30),
              child: const Text('Tampilkan riwayat lainnya'),
            ),
          ),
      ],
    );
  }
}
