import 'dart:io';
import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';

/// Resolves the app data directory (where `config/` and `logs/` live).
/// This is the only storage file that needs path_provider/Flutter, so the
/// rest of the server code stays importable from plain Dart tests.
Future<Directory> appDataDir() async {
  final base = Platform.isAndroid
      ? await getApplicationDocumentsDirectory()
      : await getApplicationSupportDirectory();
  return base;
}

Future<Directory> appConfigDir() async {
  final base = await appDataDir();
  final dir = Directory(p.join(base.path, 'config'));
  await dir.create(recursive: true);
  return dir;
}

Future<Directory> appLogsDir() async {
  final base = await appDataDir();
  final dir = Directory(p.join(base.path, 'logs'));
  await dir.create(recursive: true);
  return dir;
}

Future<Directory> appSmsDir() async {
  final base = await appDataDir();
  final dir = Directory(p.join(base.path, 'sms'));
  await dir.create(recursive: true);
  return dir;
}
