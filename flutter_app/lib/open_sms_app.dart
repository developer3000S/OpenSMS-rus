import 'dart:async';
import 'dart:io';
import 'package:flutter/material.dart';
import 'package:flutter_foreground_task/flutter_foreground_task.dart';
import 'sms/android_sms_channel.dart';
import 'storage/config_store.dart';
import 'storage/log_service.dart';
import 'storage/app_paths.dart';
import 'server/server_controller.dart';
import 'screens/home_screen.dart';
import 'screens/settings_screen.dart';
import 'screens/logs_screen.dart';

class OpenSmsApp extends StatelessWidget {
  const OpenSmsApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'OpenSMS',
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(seedColor: Colors.blue),
        useMaterial3: true,
      ),
      home: const MainScreen(),
    );
  }
}

class MainScreen extends StatefulWidget {
  const MainScreen({super.key});

  @override
  State<MainScreen> createState() => _MainScreenState();
}

class _MainScreenState extends State<MainScreen> {
  int _selectedIndex = 0;
  ConfigStore? _configStore;
  LogService? _logService;
  ServerController? _serverController;
  Future<void>? _initFuture;

  @override
  void initState() {
    super.initState();
    _initFuture = _init();
  }

  Future<void> _init() async {
    _configStore = ConfigStore(configDir: await appConfigDir());
    _logService = await LogService.createAt(await appLogsDir());
    _serverController = ServerController(_configStore!, _logService!);

    // Native delivery reports arrive in the main isolate; forward them
    // to the foreground-service isolate (Android) or apply them to the
    // in-process desktop server (see ServerController).
    if (Platform.isAndroid) {
      installDeliveryReportHandler((trackingId, outcome) {
        FlutterForegroundTask.sendDataToTask({
          'command': 'deliveryReport',
          'trackingId': trackingId,
          'outcome': outcome,
        });
      });
    } else {
      installDeliveryReportHandler((trackingId, outcome) {
        _serverController?.applyDeliveryReport(trackingId, outcome);
      });
    }

    // Initialize foreground task service
    _initService();

    // Load config and auto-start if enabled
    final config = await _configStore!.getConfig();
    if (config['boot'] == true) {
      await _serverController!.startServer(config['port'] as int);
    }
  }

  void _initService() {
    FlutterForegroundTask.init(
      androidNotificationOptions: AndroidNotificationOptions(
        channelId: 'opensms_foreground',
        channelName: 'OpenSMS Service',
        channelDescription: 'OpenSMS API server is running',
        onlyAlertOnce: true,
      ),
      iosNotificationOptions: const IOSNotificationOptions(
        showNotification: false,
        playSound: false,
      ),
      foregroundTaskOptions: ForegroundTaskOptions(
        eventAction: ForegroundTaskEventAction.repeat(5000),
        autoRunOnBoot: true,
        autoRunOnMyPackageReplaced: true,
        allowWakeLock: true,
        allowWifiLock: true,
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return FutureBuilder<void>(
      future: _initFuture,
      builder: (context, snapshot) {
        if (snapshot.connectionState != ConnectionState.done ||
            _configStore == null ||
            _logService == null ||
            _serverController == null) {
          return const Scaffold(
            body: Center(child: CircularProgressIndicator()),
          );
        }
        return _buildBody();
      },
    );
  }

  Widget _buildBody() {
    return Scaffold(
      appBar: AppBar(
        title: const Text('OpenSMS'),
        backgroundColor: Theme.of(context).colorScheme.inversePrimary,
        actions: [
          IconButton(
            icon: const Icon(Icons.refresh),
            onPressed: () => _serverController!.refreshStatus(),
          ),
        ],
      ),
      body: IndexedStack(
        index: _selectedIndex,
        children: [
          HomeScreen(
            configStore: _configStore!,
            serverController: _serverController!,
          ),
          SettingsScreen(
            configStore: _configStore!,
            serverController: _serverController!,
          ),
          LogsScreen(logService: _logService!),
        ],
      ),
      bottomNavigationBar: NavigationBar(
        selectedIndex: _selectedIndex,
        onDestinationSelected: (index) =>
            setState(() => _selectedIndex = index),
        destinations: const [
          NavigationDestination(
            icon: Icon(Icons.sms),
            label: 'SMS',
          ),
          NavigationDestination(
            icon: Icon(Icons.build),
            label: 'Настройки',
          ),
          NavigationDestination(
            icon: Icon(Icons.article),
            label: 'Логи',
          ),
        ],
      ),
    );
  }

  @override
  void dispose() {
    _serverController?.dispose();
    super.dispose();
  }
}