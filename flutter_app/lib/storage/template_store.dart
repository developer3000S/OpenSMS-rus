import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'package:path/path.dart' as p;
import '../sms/message_template.dart';

/// JSONL-backed store for message templates: `<data>/sms/templates.json`,
/// one JSON object per line.
class TemplateStore {
  final File _file;
  final List<MessageTemplate> _templates = [];

  TemplateStore._(this._file);

  static Future<TemplateStore> createAt(Directory smsDir) async {
    await smsDir.create(recursive: true);
    final store =
        TemplateStore._(File(p.join(smsDir.path, 'templates.json')));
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
            _templates.add(MessageTemplate.fromJson(decoded));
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
    for (final t in _templates) {
      buffer.writeln(jsonEncode(t.toJson()));
    }
    await _file.writeAsString(buffer.toString(), flush: true);
  }

  List<MessageTemplate> get all => List.unmodifiable(_templates);

  MessageTemplate? byId(String id) {
    for (final t in _templates) {
      if (t.id == id) return t;
    }
    return null;
  }

  String _newId() {
    const chars = '0123456789abcdefghijklmnopqrstuvwxyz';
    final r = Random.secure();
    final suffix =
        List.generate(12, (_) => chars[r.nextInt(chars.length)]).join();
    return 'tpl_$suffix';
  }

  Future<MessageTemplate> add(String text) async {
    final template = MessageTemplate(id: _newId(), text: text);
    _templates.add(template);
    await _persist();
    return template;
  }

  Future<MessageTemplate?> update(String id, String text) async {
    final index = _templates.indexWhere((t) => t.id == id);
    if (index < 0) return null;
    final updated = MessageTemplate(id: id, text: text);
    _templates[index] = updated;
    await _persist();
    return updated;
  }

  Future<bool> delete(String id) async {
    final before = _templates.length;
    _templates.removeWhere((t) => t.id == id);
    if (_templates.length == before) return false;
    await _persist();
    return true;
  }
}
