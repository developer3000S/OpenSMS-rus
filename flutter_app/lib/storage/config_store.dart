import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'package:crypto/crypto.dart';
import 'package:path/path.dart' as p;

/// Persistent storage compatible with the Python version.
/// `config/config.json` and `config/keys.json` use the same JSON shape:
/// config has app/port/boot/permissions fields; keys maps a SHA-256 hash
/// to {"name":"opensms","scopes":["sms:write"]}.
class ConfigStore {
  static const appName = 'opensms';
  static const defaultPort = 9292;

  /// Directory holding config.json/keys.json. Supplied by the app layer
  /// (see app_paths.dart) so this class stays free of Flutter imports.
  Directory? _configDir;

  ConfigStore({Directory? configDir}) : _configDir = configDir;

  Future<Directory> ensureConfigDir() async {
    if (_configDir != null) {
      await _configDir!.create(recursive: true);
      return _configDir!;
    }
    // Fallback for tests/plain Dart: <cwd>/.opensms/config
    final dir = Directory(p.join(Directory.current.path, '.opensms', 'config'));
    await dir.create(recursive: true);
    _configDir = dir;
    return dir;
  }

  String _path(String name) => p.join(_configDir!.path, name);

  Future<Map<String, dynamic>> getConfig() async {
    final dir = await ensureConfigDir();
    final file = File(p.join(dir.path, 'config.json'));
    if (await file.exists()) {
      try {
        final content = await file.readAsString();
        final data = jsonDecode(content) as Map<String, dynamic>;
        return {
          'app': data['app'] ?? appName,
          'port': (data['port'] is int) ? data['port'] : defaultPort,
          'boot': data['boot'] ?? false,
          'permissions': data['permissions'] ?? false,
        };
      } catch (_) {
        // fall through to defaults
      }
    }
    final defaults = {
      'app': appName,
      'port': defaultPort,
      'boot': false,
      'permissions': false,
    };
    await saveConfig(defaults);
    return defaults;
  }

  Future<void> saveConfig(Map<String, dynamic> config) async {
    final dir = await ensureConfigDir();
    final file = File(p.join(dir.path, 'config.json'));
    await file.writeAsString(jsonEncode(config));
  }

  // ---- API keys (SHA-256 hashes, like the Python build) ----

  String hashApiKey(String rawKey) =>
      sha256.convert(utf8.encode(rawKey)).toString();

  Future<Map<String, dynamic>> getApiKeys() async {
    final dir = await ensureConfigDir();
    final file = File(p.join(dir.path, 'keys.json'));
    if (await file.exists()) {
      try {
        final content = await file.readAsString();
        if (content.trim().isEmpty) return {};
        return jsonDecode(content) as Map<String, dynamic>;
      } catch (_) {
        return {};
      }
    }
    return {};
  }

  /// Generates `osms_<token>`, stores only its hash, returns the raw key.
  Future<String> generateNewApiKey() async {
    final rawKey = 'osms_${_generateToken(43)}';
    final hash = hashApiKey(rawKey);
    final keys = {
      hash: {
        'name': appName,
        'scopes': ['sms:write'],
      }
    };
    final dir = await ensureConfigDir();
    final file = File(p.join(dir.path, 'keys.json'));
    await file.writeAsString(jsonEncode(keys));
    return rawKey;
  }

  Future<bool> keyExists(String rawKey) async {
    final keys = await getApiKeys();
    return keys.containsKey(hashApiKey(rawKey));
  }

  Future<bool> hasAnyKey() async {
    final keys = await getApiKeys();
    return keys.isNotEmpty;
  }

  String _generateToken(int length) {
    // URL-safe alphabet, similar to Python's secrets.token_urlsafe
    const chars =
        'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_';
    final r = Random.secure();
    var result = '';
    for (var i = 0; i < length; i++) {
      result += chars[r.nextInt(chars.length)];
    }
    return result;
  }

  String get keysPath => _path('keys.json');
}
