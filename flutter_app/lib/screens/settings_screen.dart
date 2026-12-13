import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../storage/config_store.dart';
import '../server/server_controller.dart';

class SettingsScreen extends StatefulWidget {
  final ConfigStore configStore;
  final ServerController serverController;

  const SettingsScreen({
    super.key,
    required this.configStore,
    required this.serverController,
  });

  @override
  State<SettingsScreen> createState() => _SettingsScreenState();
}

class _SettingsScreenState extends State<SettingsScreen> {
  final _portController = TextEditingController();
  bool _boot = false;
  bool _loading = true;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    final config = await widget.configStore.getConfig();
    if (!mounted) return;
    setState(() {
      _portController.text = config['port'].toString();
      _boot = config['boot'] == true;
      _loading = false;
    });
  }

  @override
  void dispose() {
    _portController.dispose();
    super.dispose();
  }

  Future<void> _save({bool? boot}) async {
    final config = await widget.configStore.getConfig();
    final portText = _portController.text.trim();
    final port = int.tryParse(portText);
    if (port != null && port >= 1025 && port <= 65535) {
      config['port'] = port;
    }
    if (boot != null) config['boot'] = boot;
    await widget.configStore.saveConfig(config);
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      const SnackBar(content: Text('Настройки сохранены.')),
    );
    setState(() {
      if (boot != null) _boot = boot;
    });
  }

  Future<void> _reset() async {
    await widget.configStore.saveConfig({
      'app': ConfigStore.appName,
      'port': ConfigStore.defaultPort,
      'boot': false,
      'permissions': false,
    });
    if (!mounted) return;
    setState(() {
      _portController.text = ConfigStore.defaultPort.toString();
      _boot = false;
    });
    ScaffoldMessenger.of(context).showSnackBar(
      const SnackBar(content: Text('Настройки сброшены!')),
    );
  }

  Future<void> _newApiKey() async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Создать API-ключ'),
        content: const Text(
          'Хотите сгенерировать новый API-ключ? Старые ключи перестанут действовать.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('Отмена'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('Generate'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;

    final rawKey = await widget.configStore.generateNewApiKey();
    await Clipboard.setData(ClipboardData(text: rawKey));
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Ваш новый API-ключ'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Text(
              'Ключ уже скопирован, вы можете вставить его в любое место. Этот экран появляется только один раз, обязательно скопируйте ключ и храните его в надёжном месте!',
            ),
            const SizedBox(height: 12),
            TextField(
              controller: TextEditingController(text: rawKey),
              readOnly: true,
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('Отмена'),
          ),
          FilledButton(
            onPressed: () {
              Clipboard.setData(ClipboardData(text: rawKey));
              Navigator.pop(context);
            },
            child: const Text('Скопировать'),
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    if (_loading) {
      return const Center(child: CircularProgressIndicator());
    }
    return ListView(
      padding: const EdgeInsets.all(16),
      children: [
        Row(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            FilledButton.icon(
              onPressed: _save,
              icon: const Icon(Icons.save),
              label: const Text('Сохранить'),
              style: FilledButton.styleFrom(backgroundColor: Colors.green),
            ),
            const SizedBox(width: 12),
            FilledButton.icon(
              onPressed: _reset,
              icon: const Icon(Icons.undo),
              label: const Text('Сбросить'),
              style: FilledButton.styleFrom(backgroundColor: Colors.black),
            ),
          ],
        ),
        const SizedBox(height: 24),
        SwitchListTile(
          secondary: const Icon(Icons.rocket_launch),
          title: const Text('Автозапуск API-сервера'),
          subtitle: const Text('Запускается при запуске приложения'),
          value: _boot,
          onChanged: (value) => _save(boot: value),
        ),
        ListTile(
          leading: const Icon(Icons.dns),
          title: const Text('Номер порта'),
          subtitle: const Text('(1025 - 65535) • Перезапустите сервер'),
          trailing: SizedBox(
            width: 120,
            child: TextField(
              controller: _portController,
              keyboardType: TextInputType.number,
              inputFormatters: [FilteringTextInputFormatter.digitsOnly],
              decoration: const InputDecoration(
                border: OutlineInputBorder(),
                hintText: '9292',
              ),
            ),
          ),
        ),
        ListTile(
          leading: const Icon(Icons.key),
          title: const Text('API-ключ'),
          subtitle: const Text('Старый ключ перестанет работать'),
          trailing: IconButton.filled(
            icon: const Icon(Icons.autorenew),
            onPressed: _newApiKey,
            tooltip: 'Создать новый API-ключ',
          ),
        ),
      ],
    );
  }
}
