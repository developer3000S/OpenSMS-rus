import 'package:flutter/material.dart';
import 'package:flutter_foreground_task/flutter_foreground_task.dart';
import 'open_sms_app.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();

  // Initialize foreground task communication port for UI <-> task isolate.
  FlutterForegroundTask.initCommunicationPort();

  runApp(const OpenSmsApp());
}