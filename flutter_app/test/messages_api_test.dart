import 'dart:convert';
import 'dart:io';
import 'package:test/test.dart';
import 'package:flutter_app/server/sms_server.dart';
import 'package:flutter_app/sms/sms_sender.dart';
import 'package:flutter_app/storage/config_store.dart';
import 'package:flutter_app/storage/message_store.dart';

class _TestConfigStore extends ConfigStore {
  final Map<String, dynamic> _keys = {};
  final Map<String, dynamic> _config = {
    'app': 'opensms',
    'port': 9292,
    'boot': false,
    'permissions': false,
  };

  @override
  Future<Map<String, dynamic>> getConfig() async => _config;

  @override
  Future<void> saveConfig(Map<String, dynamic> config) async =>
      _config.addAll(config);

  @override
  Future<Map<String, dynamic>> getApiKeys() async => _keys;

  @override
  Future<String> generateNewApiKey() async {
    const raw = 'osms_testkey1234567890';
    _keys[hashApiKey(raw)] = {
      'name': 'opensms',
      'scopes': ['sms:write'],
    };
    return raw;
  }
}

void main() {
  group('Phase-1 messages API', () {
    late _TestConfigStore store;
    late MessageStore messageStore;
    late SmsServer server;
    late String apiKey;
    late Directory tempDir;

    setUp(() async {
      tempDir = await Directory.systemTemp.createTemp('opensms_test_');
      store = _TestConfigStore();
      apiKey = await store.generateNewApiKey();
      messageStore = await MessageStore.createAt(
          Directory('${tempDir.path}/sms'));
      final logs = <String>[];
      server = SmsServer(store, logs.add, DesktopSmsSender(),
          address: InternetAddress.loopbackIPv4,
          messageStore: messageStore);
      await server.start(0);
    });

    tearDown(() async {
      await server.stop();
      if (await tempDir.exists()) await tempDir.delete(recursive: true);
    });

    Future<({int status, Map<String, dynamic> body})> call(
      String method,
      String path, {
      Map<String, dynamic>? body,
      String? auth,
    }) async {
      final client = HttpClient();
      final request = await client.openUrl(
          method, Uri.parse('http://127.0.0.1:${server.port}$path'));
      request.headers.contentType = ContentType.json;
      if (auth != null) request.headers.set('authorization', 'Bearer $auth');
      if (body != null) request.write(jsonEncode(body));
      final response = await request.close();
      final text = await response.transform(utf8.decoder).join();
      client.close();
      final decoded = text.isEmpty
          ? <String, dynamic>{}
          : jsonDecode(text) as Map<String, dynamic>;
      return (status: response.statusCode, body: decoded);
    }

    test('create -> 202, then dispatched via dispatcher', () async {
      final created = await call('POST', '/sms/messages', auth: apiKey, body: {
        'number': '+79991234567',
        'text': 'Hello!',
      });
      expect(created.status, 202);
      expect(created.body['number'], '+79991234567');
      expect(created.body['segments'], 1);
      expect(created.body['encoding'], 'GSM-7');

      // Dispatcher sends queued messages promptly on desktop stub.
      await Future.delayed(const Duration(milliseconds: 400));
      final fetched = await call(
          'GET', '/sms/messages/${created.body['id']}',
          auth: apiKey);
      expect(fetched.status, 200);
      expect(fetched.body['status'], 'dispatched');
    });

    test('scheduled message can be cancelled; dispatched cannot', () async {
      final future = DateTime.now()
          .toUtc()
          .add(const Duration(hours: 2))
          .toIso8601String();
      final created = await call('POST', '/sms/messages', auth: apiKey, body: {
        'number': '+79991234567',
        'text': 'Later',
        'sendAt': future,
      });
      expect(created.status, 202);
      expect(created.body['status'], 'scheduled');

      final cancelled = await call(
          'POST', '/sms/messages/${created.body['id']}/cancel',
          auth: apiKey);
      expect(cancelled.status, 200);
      expect(cancelled.body['status'], 'cancelled');

      final again = await call(
          'POST', '/sms/messages/${created.body['id']}/cancel',
          auth: apiKey);
      expect(again.status, 409);
    });

    test('clientRequestId makes create idempotent', () async {
      final payload = {
        'clientRequestId': 'req-42',
        'number': '+79991234567',
        'text': 'Hi',
      };
      final first = await call('POST', '/sms/messages',
          auth: apiKey, body: payload);
      final second = await call('POST', '/sms/messages',
          auth: apiKey, body: payload);
      expect(first.status, 202);
      expect(second.status, 202);
      expect(second.body['id'], first.body['id']);
    });

    test('batch returns partial success', () async {
      final resp = await call('POST', '/sms/messages/batch', auth: apiKey,
          body: {
            'messages': [
              {'number': '+79991234567', 'text': 'ok'},
              {'number': '12345', 'text': 'bad'},
            ]
          });
      expect(resp.status, 202);
      final results = resp.body['results'] as List;
      expect(results.length, 2);
      expect(results[0]['status'], isNot('rejected'));
      expect(results[1]['status'], 'rejected');
    });

    test('validate reports encoding/segments without sending', () async {
      final resp = await call('POST', '/sms/validate', auth: apiKey, body: {
        'number': '+7 (999) 123-45-67',
        'text': 'Привет',
      });
      expect(resp.status, 200);
      expect(resp.body['valid'], true);
      expect(resp.body['number'], '+79991234567');
      expect(resp.body['encoding'], 'UCS-2');
      expect(resp.body['segments'], 1);
    });

    test('list + stats reflect stored messages', () async {
      await call('POST', '/sms/messages', auth: apiKey, body: {
        'number': '+79991234567',
        'text': 'one',
      });
      await Future.delayed(const Duration(milliseconds: 300));
      final list = await call('GET', '/sms/messages?limit=10', auth: apiKey);
      expect(list.status, 200);
      expect(list.body['total'], greaterThanOrEqualTo(1));

      final stats =
          await call('GET', '/sms/stats', auth: apiKey);
      expect(stats.status, 200);
      expect(stats.body['total'], greaterThanOrEqualTo(1));
      expect(stats.body['dispatched'], greaterThanOrEqualTo(1));
    });

    test('retry of failed message creates linked copy', () async {
      // Cancel a scheduled message, then retry it.
      final future = DateTime.now()
          .toUtc()
          .add(const Duration(hours: 3))
          .toIso8601String();
      final created = await call('POST', '/sms/messages', auth: apiKey, body: {
        'number': '+79991234567',
        'text': 'retry me',
        'sendAt': future,
      });
      final id = created.body['id'] as String;
      await call('POST', '/sms/messages/$id/cancel', auth: apiKey);

      final retried = await call('POST', '/sms/messages/$id/retry',
          auth: apiKey);
      expect(retried.status, 202);
      expect(retried.body['retryOf'], id);
      expect(retried.body['id'], isNot(id));
    });

    test('unauthorized requests get 401', () async {
      final resp = await call('GET', '/sms/messages', auth: 'osms_wrong');
      expect(resp.status, 401);
      final noKey = await call('GET', '/sms/messages');
      expect(noKey.status, 401);
    });
  });
}
