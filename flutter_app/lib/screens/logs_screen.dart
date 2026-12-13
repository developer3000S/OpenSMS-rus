import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../storage/log_service.dart';

class LogsScreen extends StatefulWidget {
  final LogService logService;

  const LogsScreen({super.key, required this.logService});

  @override
  State<LogsScreen> createState() => _LogsScreenState();
}

class _LogsScreenState extends State<LogsScreen> {
  List<String> _logs = [];

  @override
  void initState() {
    super.initState();
    _refresh();
  }

  void _refresh() {
    final raw = widget.logService.getApiLogs();
    final lines = raw.map((l) => l.trim()).where((l) => l.isNotEmpty).toList();
    setState(() => _logs = lines.reversed.toList());
  }

  void _copyLogs() {
    final text = _logs.reversed.join('\n');
    Clipboard.setData(ClipboardData(text: text));
    ScaffoldMessenger.of(context).showSnackBar(
      const SnackBar(content: Text('Логи скопированы')),
    );
  }

  void _clearLogs() {
    widget.logService.clearLogs();
    setState(() => _logs = []);
    ScaffoldMessenger.of(context).showSnackBar(
      const SnackBar(content: Text('Логи очищены')),
    );
  }

  @override
  Widget build(BuildContext context) {
    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.all(8),
          child: Row(
            mainAxisAlignment: MainAxisAlignment.end,
            children: [
              IconButton(
                icon: const Icon(Icons.refresh),
                tooltip: 'Обновить',
                onPressed: _refresh,
              ),
              IconButton(
                icon: const Icon(Icons.copy),
                tooltip: 'Скопировать логи',
                onPressed: _copyLogs,
              ),
              IconButton(
                icon: const Icon(Icons.clear_all),
                tooltip: 'Очистить логи',
                onPressed: _clearLogs,
              ),
            ],
          ),
        ),
        const Divider(height: 1),
        Expanded(
          child: _logs.isEmpty
              ? const Center(child: Text('Логов пока нет!'))
              : ListView.builder(
                  padding: const EdgeInsets.all(12),
                  itemCount: _logs.length,
                  itemBuilder: (context, index) => Text(
                    _logs[index],
                    style: Theme.of(context).textTheme.bodySmall,
                  ),
                ),
        ),
      ],
    );
  }
}
