import 'dart:convert';
import 'dart:io';
import 'package:path/path.dart' as p;
import '../sms/sms_message.dart';

/// Called after a message's status changed (persisted), e.g. to fan out
/// webhook notifications. Exceptions thrown here are swallowed by callers.
typedef MessageTransitionCallback = Future<void> Function(SmsMessage message);

/// JSONL-backed store for SMS messages: `<data>/sms/messages.json`,
/// one JSON object per line. In-memory mirror is kept in sync on writes.
class MessageStore {
  final File _file;
  final List<SmsMessage> _messages = [];

  MessageStore._(this._file);

  static Future<MessageStore> createAt(Directory smsDir) async {
    await smsDir.create(recursive: true);
    final store = MessageStore._(File(p.join(smsDir.path, 'messages.json')));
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
            _messages.add(SmsMessage.fromJson(decoded));
          }
        } catch (_) {
          // Skip corrupted lines; never crash the API on load.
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

  List<SmsMessage> get all => List.unmodifiable(_messages);

  SmsMessage? byId(String id) {
    for (final m in _messages) {
      if (m.id == id) return m;
    }
    return null;
  }

  SmsMessage? byClientRequestId(String clientRequestId) {
    for (final m in _messages) {
      if (m.clientRequestId == clientRequestId) return m;
    }
    return null;
  }

  Future<void> add(SmsMessage message) async {
    _messages.add(message);
    await _persist();
  }

  Future<void> update(SmsMessage message) async {
    message.touch();
    await _persist();
  }

  /// Applies a status transition, persists, then notifies [onTransition].
  /// No-ops (returns false) when the message is already in [newStatus].
  Future<bool> transition(
    SmsMessage message,
    String newStatus, {
    String? error,
    String? detail,
    MessageTransitionCallback? onTransition,
  }) async {
    final changed = message.transitionTo(
      newStatus,
      detail: detail ?? error,
    );
    message.error = error;
    if (!changed) {
      await update(message);
      if (onTransition != null) await onTransition(message);
      return false;
    }
    await update(message);
    if (onTransition != null) {
      // Webhook fan-out must never break the message flow.
      try {
        await onTransition(message);
      } catch (_) {
        // ignore; dispatcher already logged what it could
      }
    }
    return true;
  }

  /// Filtered, paginated listing (newest first).
  ({List<SmsMessage> items, int total}) list({
    String? status,
    String? number,
    DateTime? from,
    DateTime? to,
    int limit = 50,
    int offset = 0,
  }) {
    var filtered = _messages.where((m) {
      if (status != null && m.status != status) return false;
      if (number != null && m.number != number) return false;
      if (from != null && m.createdAt.isBefore(from.toUtc())) return false;
      if (to != null && m.createdAt.isAfter(to.toUtc())) return false;
      return true;
    }).toList();
    filtered.sort((a, b) => b.createdAt.compareTo(a.createdAt));
    final total = filtered.length;
    if (offset > 0) {
      filtered = offset >= filtered.length
          ? <SmsMessage>[]
          : filtered.sublist(offset);
    }
    if (filtered.length > limit) {
      filtered = filtered.sublist(0, limit);
    }
    return (items: filtered, total: total);
  }
}
