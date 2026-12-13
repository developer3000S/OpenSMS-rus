import 'dart:io';
import 'package:path/path.dart' as p;

/// Log service: appends lines to `logs/api_logs.json` next to `config/`,
/// mirroring the Python version's layout (`<base>/logs/api_logs.json`).
class LogService {
  final File _logFile;

  LogService._(this._logFile);

  /// Directory is supplied by the app layer (app_paths.dart) to keep this
  /// class free of Flutter imports.
  static Future<LogService> createAt(Directory logDir) async {
    await logDir.create(recursive: true);
    return LogService._(File(p.join(logDir.path, 'api_logs.json')));
  }

  void writeLog(String message) {
    final now = DateTime.now();
    final timestamp =
        '${now.year}-${now.month.toString().padLeft(2, '0')}-${now.day.toString().padLeft(2, '0')} '
        '${now.hour.toString().padLeft(2, '0')}:${now.minute.toString().padLeft(2, '0')}:${now.second.toString().padLeft(2, '0')}';
    try {
      _logFile.writeAsStringSync('[$timestamp] $message\n',
          mode: FileMode.append);
    } catch (_) {
      // Logging must never crash the API.
    }
  }

  List<String> getApiLogs() {
    try {
      if (_logFile.existsSync()) {
        return _logFile.readAsStringSync().split('\n');
      }
    } catch (_) {
      // ignore
    }
    return [];
  }

  void clearLogs() {
    try {
      _logFile.writeAsStringSync('', mode: FileMode.write);
    } catch (_) {
      // ignore
    }
  }

  void dispose() {}
}
