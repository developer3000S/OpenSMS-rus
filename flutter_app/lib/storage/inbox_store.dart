import 'dart:convert';
import 'dart:io';
import 'package:path/path.dart' as p;
import '../sms/incoming_message.dart';

/// JSONL-backed store for incoming SMS: `<data>/sms/inbox.json`.
/// Populated from the Android SMS provider (read) by the app layer.
class InboxStore {
  final File _file;
  final List<IncomingMessage> _messages = [];

  InboxStore._(this._file);

  static Future<InboxStore> createAt(Directory smsDir) async {
    await smsDir.create(recursive: true);
    final store = InboxStore._(File(p.join(smsDir.path, 'inbox.json')));
    await store._load();
    return store;
  }

  Future<void> _load() async {
    if (!await _file.exists()) return;
    try {
      final lines = await _file.readAsLines();
      for (final line in lines) {
        final trimmed = line.trim();
        if (trimmed.isEmpty) continue;
        try {
          final decoded = jsonDecode(trimmed);
          if (decoded is Map<String, dynamic>) {
            _messages.add(IncomingMessage.fromJson(decoded));
          }
        } catch (_) {
          // Skip corrupted lines.
        }
      }
    } catch (_) {
      // ignore read errors
    }
  }

  Future<void> _persist() async {
    final buffer = StringBuffer();
    for (final m in _messages) {
      buffer.writeln(jsonEncode(m.toJson()));
    }
    await _file.writeAsString(buffer.toString(), flush: true);
  }

  List<IncomingMessage> get all => List.unmodifiable(_messages);

  IncomingMessage? byId(String id) {
    for (final m in _messages) {
      if (m.id == id) return m;
    }
    return null;
  }

  /// Replaces all inbox contents (used when syncing from the provider).
  Future<void> replaceAll(List<IncomingMessage> messages) async {
    _messages
      ..clear()
      ..addAll(messages);
    await _persist();
  }

  Future<void> add(IncomingMessage message) async {
    _messages.add(message);
    await _persist();
  }

  ({List<IncomingMessage> items, int total}) list({
    String? sender,
    DateTime? from,
    DateTime? to,
    int limit = 50,
    int offset = 0,
  }) {
    var filtered = _messages.where((m) {
      if (sender != null && m.sender != sender) return false;
      if (from != null && m.receivedAt.isBefore(from.toUtc())) return false;
      if (to != null && m.receivedAt.isAfter(to.toUtc())) return false;
      return true;
    }).toList();
    filtered.sort((a, b) => b.receivedAt.compareTo(a.receivedAt));
    final total = filtered.length;
    if (offset > 0) {
      filtered =
          offset >= filtered.length ? <IncomingMessage>[] : filtered.sublist(offset);
    }
    if (filtered.length > limit) filtered = filtered.sublist(0, limit);
    return (items: filtered, total: total);
  }
}
