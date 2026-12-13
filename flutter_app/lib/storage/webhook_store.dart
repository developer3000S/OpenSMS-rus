import 'dart:convert';
import 'dart:io';
import 'package:path/path.dart' as p;
import '../sms/webhook_subscription.dart';

/// JSONL-backed store for webhook subscriptions:
/// `<data>/sms/webhooks.json`, one JSON object per line.
class WebhookStore {
  final File _file;
  final List<WebhookSubscription> _subscriptions = [];

  WebhookStore._(this._file);

  static Future<WebhookStore> createAt(Directory smsDir) async {
    await smsDir.create(recursive: true);
    final store =
        WebhookStore._(File(p.join(smsDir.path, 'webhooks.json')));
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
            _subscriptions.add(WebhookSubscription.fromJson(decoded));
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
    for (final s in _subscriptions) {
      buffer.writeln(jsonEncode(s.toJson()));
    }
    await _file.writeAsString(buffer.toString(), flush: true);
  }

  List<WebhookSubscription> get all => List.unmodifiable(_subscriptions);

  WebhookSubscription? byId(String id) {
    for (final s in _subscriptions) {
      if (s.id == id) return s;
    }
    return null;
  }

  Future<void> add(WebhookSubscription subscription) async {
    _subscriptions.add(subscription);
    await _persist();
  }

  Future<bool> delete(String id) async {
    final before = _subscriptions.length;
    _subscriptions.removeWhere((s) => s.id == id);
    if (_subscriptions.length == before) return false;
    await _persist();
    return true;
  }

  /// Active subscriptions interested in [event].
  List<WebhookSubscription> forEvent(String event) =>
      _subscriptions.where((s) => s.wants(event)).toList();
}
