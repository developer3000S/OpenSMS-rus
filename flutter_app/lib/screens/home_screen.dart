import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../storage/config_store.dart';
import '../network/network_interfaces.dart';
import '../server/server_controller.dart';

class HomeScreen extends StatefulWidget {
  final ConfigStore configStore;
  final ServerController serverController;

  const HomeScreen({
    super.key,
    required this.configStore,
    required this.serverController,
  });

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> {
  StreamSubscription<ServerStatus>? _statusSub;
  ServerStatus _status = ServerStatus.stopped;
  List<NetworkInterfaceInfo> _interfaces = [];
  int _port = ConfigStore.defaultPort;
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    _status = widget.serverController.status;
    _loadPort();
    _statusSub = widget.serverController.statusStream.listen((s) {
      if (!mounted) return;
      setState(() => _status = s);
      if (s == ServerStatus.running) _loadInterfaces();
    });
  }

  Future<void> _loadPort() async {
    final config = await widget.configStore.getConfig();
    if (!mounted) return;
    setState(() => _port = config['port'] as int);
  }

  Future<void> _loadInterfaces() async {
    final ifaces = await getNetworkIps();
    if (!mounted) return;
    setState(() => _interfaces = ifaces);
  }

  Future<void> _toggleServer() async {
    setState(() => _busy = true);
    try {
      // On Android we need SEND_SMS / notifications permissions first.
      // The platform channel (MainActivity) requests them; keep it simple:
      final ok = _status == ServerStatus.running
          ? await widget.serverController.stopServer()
          : await widget.serverController.startServer(_port);
      if (!mounted) return;
      if (!ok) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(content: Text('Не удалось запустить сервер')),
        );
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  String get _statusText {
    switch (_status) {
      case ServerStatus.running:
        return 'API-сервер работает на порту: $_port';
      case ServerStatus.starting:
        return 'Запуск сервера...';
      case ServerStatus.stopping:
        return 'Остановка сервера...';
      case ServerStatus.bindError:
        return 'Ошибка привязки порта $_port';
      case ServerStatus.stopped:
        return 'API-сервер не запущен';
    }
  }

  @override
  void dispose() {
    _statusSub?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final running = _status == ServerStatus.running;
    return ListView(
      padding: const EdgeInsets.all(16),
      children: [
        Card(
          color: const Color(0xFF17345C),
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text(
                  'SMS API / ШЛЮЗ',
                  style: TextStyle(color: Color(0xFFB8CAE2), fontSize: 16),
                ),
                const SizedBox(height: 8),
                Text(
                  'Статус',
                  style: Theme.of(context).textTheme.titleSmall?.copyWith(
                        color: Colors.white,
                      ),
                ),
                const SizedBox(height: 4),
                Text(
                  _statusText,
                  style: const TextStyle(color: Color(0xFFE4ECF7)),
                ),
                const SizedBox(height: 16),
                Center(
                  child: ElevatedButton.icon(
                    onPressed: _busy ? null : _toggleServer,
                    icon: Icon(running ? Icons.stop : Icons.play_arrow),
                    label: Text(
                      running ? 'Остановить сервер' : 'Запустить сервер',
                    ),
                    style: ElevatedButton.styleFrom(
                      backgroundColor:
                          running ? Colors.orange : Colors.green,
                      foregroundColor: Colors.white,
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
        const SizedBox(height: 16),
        if (running) ...[
          Card(
            color: const Color(0xFF0B4537),
            child: Padding(
              padding: const EdgeInsets.all(16),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Text(
                    'API Endpoints',
                    style: TextStyle(color: Color(0xFFB8CAE2), fontSize: 16),
                  ),
                  const SizedBox(height: 12),
                  _EndpointRow(
                    url: 'http://127.0.0.1:$_port/sms',
                    label: 'localhost',
                  ),
                  for (final iface in _interfaces)
                    _EndpointRow(
                      url: 'http://${iface.ip}:$_port/sms',
                      label: iface.type == 'wifi'
                          ? 'WiFi: ${iface.ifaceName}'
                          : 'Eth: ${iface.ifaceName}',
                    ),
                  const SizedBox(height: 12),
                  Center(
                    child: OutlinedButton.icon(
                      onPressed: () => _copy('http://127.0.0.1:$_port/docs'),
                      icon: const Icon(Icons.description),
                      label: const Text('Документация API'),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ],
      ],
    );
  }

  void _copy(String text) {
    Clipboard.setData(ClipboardData(text: text));
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text('Скопировано: $text')),
    );
  }
}

class _EndpointRow extends StatelessWidget {
  final String url;
  final String label;

  const _EndpointRow({required this.url, required this.label});

  @override
  Widget build(BuildContext context) {
    return ListTile(
      leading: const Icon(Icons.link, color: Colors.white70),
      title: Text(url, style: const TextStyle(color: Colors.white)),
      subtitle: Text(label, style: const TextStyle(color: Colors.white70)),
      trailing: IconButton(
        icon: const Icon(Icons.copy, color: Colors.white70),
        onPressed: () {
          Clipboard.setData(ClipboardData(text: url));
        },
      ),
    );
  }
}
