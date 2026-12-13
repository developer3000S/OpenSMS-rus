import 'dart:async';
import 'dart:io';
import 'package:flutter_foreground_task/flutter_foreground_task.dart';
import '../storage/config_store.dart';
import '../storage/inbox_store.dart';
import '../storage/log_service.dart';
import '../storage/message_store.dart';
import '../storage/template_store.dart';
import '../storage/webhook_store.dart';
import '../storage/app_paths.dart';
import 'sms_server.dart';
import '../sms/android_sms_channel.dart';

enum ServerStatus { stopped, starting, running, stopping, bindError }

/// Entry point for the foreground-service isolate. Must be top-level and
/// annotated with `@pragma('vm:entry-point')`.
@pragma('vm:entry-point')
void startCallback() {
  FlutterForegroundTask.setTaskHandler(ServerTaskHandler());
}

/// TaskHandler that runs the Shelf server on Android's foreground service.
class ServerTaskHandler extends TaskHandler {
  SmsServer? _server;
  ConfigStore? _configStore;
  int _port = ConfigStore.defaultPort;

  @override
  Future<void> onStart(DateTime timestamp, TaskStarter starter) async {
    _configStore = ConfigStore(configDir: await appConfigDir());
    final config = await _configStore!.getConfig();
    _port = config['port'] as int;

    final logService = await LogService.createAt(await appLogsDir());
    final smsSender = createPlatformSmsSender();
    final smsDir = await appSmsDir();
    final messageStore = await MessageStore.createAt(smsDir);
    final inboxStore = await InboxStore.createAt(smsDir);
    final templateStore = await TemplateStore.createAt(smsDir);
    final webhookStore = await WebhookStore.createAt(smsDir);

    _server = SmsServer(
      _configStore!,
      (String msg) => logService.writeLog(msg),
      smsSender,
      messageStore: messageStore,
      inboxStore: inboxStore,
      inboxSync: () => syncInboxToStore(inboxStore),
      templateStore: templateStore,
      webhookStore: webhookStore,
    );

    try {
      await _server!.start(_port);
      FlutterForegroundTask.sendDataToMain({
        'server': 'started',
        'port': _port,
      });
      FlutterForegroundTask.updateService(
        notificationTitle: 'OpenSMS API',
        notificationText: 'Server running on port $_port',
      );
    } catch (e) {
      FlutterForegroundTask.sendDataToMain({
        'server': 'bind_error',
        'error': e.toString(),
      });
      logService.writeLog('Error while starting the server: $e');
    }
  }

  @override
  void onRepeatEvent(DateTime timestamp) {
    // Heartbeat: tell the UI the service is alive.
    FlutterForegroundTask.sendDataToMain({
      'server': _server?.isRunning == true ? 'started' : 'stopped',
      'port': _port,
    });
  }

  @override
  void onReceiveData(Object data) {
    if (data is Map) {
      final cmd = data['command'];
      if (cmd == 'start') {
        final port = data['port'] as int? ?? _port;
        _start(port);
      } else if (cmd == 'stop') {
        _stop();
      } else if (cmd == 'deliveryReport') {
        final trackingId = data['trackingId']?.toString() ?? '';
        final outcome = data['outcome']?.toString() ?? '';
        if (trackingId.isNotEmpty && outcome.isNotEmpty) {
          _server?.applyDeliveryReport(trackingId, outcome);
        }
      }
    }
  }

  Future<void> _start(int port) async {
    if (_server == null) {
      _configStore = ConfigStore(configDir: await appConfigDir());
      final logService = await LogService.createAt(await appLogsDir());
      final smsSender = createPlatformSmsSender();
      final smsDir = await appSmsDir();
      final messageStore = await MessageStore.createAt(smsDir);
      final inboxStore = await InboxStore.createAt(smsDir);
      final templateStore = await TemplateStore.createAt(smsDir);
      final webhookStore = await WebhookStore.createAt(smsDir);
      _server = SmsServer(
        _configStore!,
        (String msg) => logService.writeLog(msg),
        smsSender,
        messageStore: messageStore,
        inboxStore: inboxStore,
        inboxSync: () => syncInboxToStore(inboxStore),
        templateStore: templateStore,
        webhookStore: webhookStore,
      );
    }
    _port = port;
    if (_server!.isRunning) await _server!.stop();
    try {
      await _server!.start(_port);
      FlutterForegroundTask.sendDataToMain({
        'server': 'started',
        'port': _port,
      });
    } catch (e) {
      FlutterForegroundTask.sendDataToMain({
        'server': 'bind_error',
        'error': e.toString(),
      });
    }
  }

  Future<void> _stop() async {
    await _server?.stop();
    FlutterForegroundTask.sendDataToMain({
      'server': 'stopped',
      'port': _port,
    });
  }

  @override
  Future<void> onDestroy(DateTime timestamp, bool isTimeout) async {
    await _server?.stop();
    _server = null;
  }

  @override
  void onNotificationButtonPressed(String id) {
    if (id == 'btn_stop') {
      _stop();
    }
  }
}

/// Main-isolate controller. On Android it drives the foreground service;
/// on desktop it runs the Shelf server directly in a background isolate.
class ServerController {
  final ConfigStore _configStore;
  final LogService _logService;
  final _statusController = StreamController<ServerStatus>.broadcast();

  ServerStatus _status = ServerStatus.stopped;
  SmsServer? _desktopServer;
  bool _serviceStarted = false;

  ServerController(this._configStore, this._logService);

  Stream<ServerStatus> get statusStream => _statusController.stream;
  ServerStatus get status => _status;
  bool get isRunning => _status == ServerStatus.running;

  void _setStatus(ServerStatus s) {
    _status = s;
    if (!_statusController.isClosed) _statusController.add(s);
  }

  void onTaskData(Object data) {
    if (data is Map) {
      final server = data['server'];
      if (server == 'started') {
        _setStatus(ServerStatus.running);
      } else if (server == 'stopped') {
        _setStatus(ServerStatus.stopped);
      } else if (server == 'bind_error') {
        _setStatus(ServerStatus.bindError);
        _logService.writeLog('Server bind error: ${data['error']}');
      }
    }
  }

  Future<void> refreshStatus() async {
    if (Platform.isAndroid) {
      final running = await FlutterForegroundTask.isRunningService;
      _setStatus(running ? ServerStatus.running : ServerStatus.stopped);
    } else {
      _setStatus(_desktopServer?.isRunning == true
          ? ServerStatus.running
          : ServerStatus.stopped);
    }
  }

  Future<bool> startServer([int? port]) async {
    final config = await _configStore.getConfig();
    final usePort = port ?? config['port'] as int;
    _setStatus(ServerStatus.starting);

    if (Platform.isAndroid) {
      final result = await FlutterForegroundTask.startService(
        serviceId: 256,
        notificationTitle: 'OpenSMS API',
        notificationText: 'Starting server on port $usePort...',
        notificationButtons: const [],
        notificationInitialRoute: '/',
        callback: startCallback,
      );
      if (result is ServiceRequestSuccess) {
        _serviceStarted = true;
        // Give TaskHandler.onStart a moment to bring the server up.
        await Future.delayed(const Duration(milliseconds: 800));
        _setStatus(ServerStatus.running);
        return true;
      }
      _setStatus(ServerStatus.bindError);
      return false;
    } else {
      _desktopServer ??= await _buildDesktopServer();
      try {
        await _desktopServer!.start(usePort);
        _setStatus(ServerStatus.running);
        return true;
      } catch (e) {
        _logService.writeLog('Error while starting the server: $e');
        _setStatus(ServerStatus.bindError);
        return false;
      }
    }
  }

  Future<SmsServer> _buildDesktopServer() async {
    final smsDir = await appSmsDir();
    final messageStore = await MessageStore.createAt(smsDir);
    final inboxStore = await InboxStore.createAt(smsDir);
    final templateStore = await TemplateStore.createAt(smsDir);
    final webhookStore = await WebhookStore.createAt(smsDir);
    return SmsServer(
      _configStore,
      (String msg) => _logService.writeLog(msg),
      createPlatformSmsSender(),
      messageStore: messageStore,
      inboxStore: inboxStore,
      inboxSync: () => syncInboxToStore(inboxStore),
      templateStore: templateStore,
      webhookStore: webhookStore,
    );
  }

  Future<bool> stopServer() async {
    _setStatus(ServerStatus.stopping);
    if (Platform.isAndroid) {
      if (_serviceStarted || await FlutterForegroundTask.isRunningService) {
        FlutterForegroundTask.sendDataToTask({
          'command': 'stop',
        });
        final result = await FlutterForegroundTask.stopService();
        _serviceStarted = false;
        _setStatus(ServerStatus.stopped);
        return result is ServiceRequestSuccess;
      }
      _setStatus(ServerStatus.stopped);
      return true;
    } else {
      await _desktopServer?.stop();
      _setStatus(ServerStatus.stopped);
      return true;
    }
  }

  /// Applies a native delivery report (desktop path, same isolate).
  /// On Android reports arrive via the foreground-service isolate.
  Future<bool> applyDeliveryReport(String trackingId, String outcome) async {
    final server = _desktopServer;
    if (server == null) return false;
    return server.applyDeliveryReport(trackingId, outcome);
  }

  /// Called by UI when user presses start/stop button.
  Future<void> toggleServer() async {
    if (isRunning) {
      await stopServer();
    } else {
      await startServer();
    }
  }

  void dispose() {
    _statusController.close();
  }
}
