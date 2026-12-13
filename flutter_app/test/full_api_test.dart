import 'dart:convert';
import 'dart:io';
import 'package:crypto/crypto.dart';
import 'package:test/test.dart';
import 'package:flutter_app/server/sms_server.dart';
import 'package:flutter_app/sms/incoming_message.dart';
import 'package:flutter_app/sms/sms_sender.dart';
import 'package:flutter_app/storage/config_store.dart';
import 'package:flutter_app/storage/inbox_store.dart';
import 'package:flutter_app/storage/message_store.dart';
import 'package:flutter_app/storage/template_store.dart';
import 'package:flutter_app/storage/webhook_store.dart';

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

/// Trackable sender double: accepts the send, then reports a delivery
/// outcome that the test can flip between polls.
class _FakeTrackedSender extends DesktopSmsSender {
  DeliveryOutcome? outcome;
  int pollCount = 0;

  @override
  Future<SendResult> sendTracked(
      String phone, String message, String trackingId) async {
    return const SendResult(accepted: true, trackable: true);
  }

  @override
  Future<DeliveryOutcome?> pollDelivery(String trackingId) async {
    pollCount++;
    return outcome;
  }
}

/// Tiny HTTP server that records webhook deliveries.
class _WebhookReceiver {
  HttpServer? _server;
  final List<Map<String, dynamic>> payloads = [];
  final List<String> signatures = [];
  final List<String> eventHeaders = [];

  int get port => _server!.port;

  Future<void> start() async {
    _server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    _server!.listen((request) async {
      final body = await utf8.decoder.bind(request).join();
      signatures.add(request.headers.value('x-opensms-signature') ?? '');
      eventHeaders.add(request.headers.value('x-opensms-event') ?? '');
      payloads.add(jsonDecode(body) as Map<String, dynamic>);
      request.response.statusCode = 200;
      await request.response.close();
    });
  }

  Future<void> stop() async => _server?.close(force: true);
}

void main() {
  group('Full SMS API', () {
    late _TestConfigStore store;
    late MessageStore messageStore;
    late InboxStore inboxStore;
    late TemplateStore templateStore;
    late WebhookStore webhookStore;
    late SmsServer server;
    late String apiKey;
    late Directory tempDir;
    late _FakeTrackedSender sender;
    late _WebhookReceiver receiver;
    late List<String> logs;

    setUp(() async {
      tempDir = await Directory.systemTemp.createTemp('opensms_full_');
      store = _TestConfigStore();
      apiKey = await store.generateNewApiKey();
      final smsDir = Directory('${tempDir.path}/sms');
      messageStore = await MessageStore.createAt(smsDir);
      inboxStore = await InboxStore.createAt(smsDir);
      templateStore = await TemplateStore.createAt(smsDir);
      webhookStore = await WebhookStore.createAt(smsDir);
      sender = _FakeTrackedSender();
      logs = <String>[];
      receiver = _WebhookReceiver();
      await receiver.start();
      server = SmsServer(
        store,
        logs.add,
        sender,
        address: InternetAddress.loopbackIPv4,
        messageStore: messageStore,
        inboxStore: inboxStore,
        templateStore: templateStore,
        webhookStore: webhookStore,
        allowPrivateWebhooks: true, // loopback receiver in tests
      );
      await server.start(0);
    });

    tearDown(() async {
      await server.stop();
      await receiver.stop();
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
      // ignore: avoid_dynamic_calls
      final decoded = text.isEmpty
          ? <String, dynamic>{}
          : jsonDecode(text) as Map<String, dynamic>;
      return (status: response.statusCode, body: decoded);
    }

    Future<String> createMessage(String text) async {
      final created = await call('POST', '/sms/messages', auth: apiKey, body: {
        'number': '+79991234567',
        'text': text,
      });
      expect(created.status, 202);
      return created.body['id'] as String;
    }

    Future<void> waitForStatus(String id, String status) async {
      for (var i = 0; i < 40; i++) {
        final fetched =
            await call('GET', '/sms/messages/$id', auth: apiKey);
        if (fetched.body['status'] == status) return;
        await Future<void>.delayed(const Duration(milliseconds: 100));
      }
      fail('Message $id did not reach status $status');
    }

    test('events record the full lifecycle of a message', () async {
      sender.outcome = DeliveryOutcome.delivered;
      final id = await createMessage('Hello events');
      await waitForStatus(id, 'delivered');

      final events = await call('GET', '/sms/messages/$id/events',
          auth: apiKey);
      expect(events.status, 200);
      expect(events.body['id'], id);
      expect(events.body['status'], 'delivered');
      final list = events.body['events'] as List;
      final statuses = list.map((e) => (e as Map)['status']).toList();
      expect(
          statuses,
          containsAllInOrder(
              ['queued', 'sending', 'dispatched', 'delivered']));
    });

    test('events for unknown message return 404', () async {
      final resp = await call('GET', '/sms/messages/msg_nope/events',
          auth: apiKey);
      expect(resp.status, 404);
    });

    test('delivery report via polling moves dispatched -> delivered',
        () async {
      sender.outcome = DeliveryOutcome.delivered;
      final id = await createMessage('track me');
      await waitForStatus(id, 'delivered');
      expect(sender.pollCount, greaterThan(0));
    });

    test('delivery report undelivered keeps error detail', () async {
      sender.outcome = DeliveryOutcome.undelivered;
      final id = await createMessage('will fail delivery');
      await waitForStatus(id, 'undelivered');
      final fetched = await call('GET', '/sms/messages/$id', auth: apiKey);
      expect(fetched.body['error'], isNotNull);
    });

    test('webhook CRUD + test ping with HMAC signature', () async {
      final created = await call('POST', '/sms/webhooks', auth: apiKey, body: {
        'url': 'http://127.0.0.1:${receiver.port}/hook',
        'events': ['sms.delivered'],
        'secret': 's3cret',
      });
      expect(created.status, 201);
      final webhookId = created.body['id'] as String;

      final listed = await call('GET', '/sms/webhooks', auth: apiKey);
      expect(listed.status, 200);
      expect(listed.body['total'], 1);

      final ping = await call(
          'POST', '/sms/webhooks/$webhookId/test',
          auth: apiKey);
      expect(ping.status, 200);
      expect(ping.body['ok'], true);
      expect(receiver.payloads, hasLength(1));
      expect(receiver.payloads.single['event'], 'sms.test');
      expect(receiver.eventHeaders.single, 'sms.test');

      // Signature must be HMAC-SHA256 of the exact body with the secret.
      final body = jsonEncode(receiver.payloads.single);
      final expected =
          'sha256=${Hmac(sha256, utf8.encode('s3cret')).convert(utf8.encode(body))}';
      expect(receiver.signatures.single, expected);

      final deleted = await call('DELETE', '/sms/webhooks/$webhookId',
          auth: apiKey);
      expect(deleted.status, 200);
      final after = await call('GET', '/sms/webhooks', auth: apiKey);
      expect(after.body['total'], 0);
    });

    test('webhook notified on delivered transition', () async {
      await call('POST', '/sms/webhooks', auth: apiKey, body: {
        'url': 'http://127.0.0.1:${receiver.port}/hook',
        'events': ['sms.delivered'],
      });
      sender.outcome = DeliveryOutcome.delivered;
      final id = await createMessage('ping the hook');
      await waitForStatus(id, 'delivered');

      // Delivery is fire-and-forget; give it a moment.
      for (var i = 0; i < 40 && receiver.payloads.isEmpty; i++) {
        await Future<void>.delayed(const Duration(milliseconds: 100));
      }
      expect(receiver.payloads, hasLength(greaterThanOrEqualTo(1)));
      final delivered = receiver.payloads
          .where((p) => p['event'] == 'sms.delivered')
          .toList();
      expect(delivered, isNotEmpty);
      final message = delivered.single['message'] as Map<String, dynamic>;
      expect(message['id'], id);
      expect(message['status'], 'delivered');
    });

    test('unknown webhook event is rejected with 400', () async {
      final resp = await call('POST', '/sms/webhooks', auth: apiKey, body: {
        'url': 'http://127.0.0.1:${receiver.port}/hook',
        'events': ['sms.exploded'],
      });
      expect(resp.status, 400);
    });

    test('templates CRUD and message creation from template', () async {
      final created = await call('POST', '/sms/templates', auth: apiKey,
          body: {
            'text': 'Hello {{name}}, your code is {{code}}',
          });
      expect(created.status, 201);
      final templateId = created.body['id'] as String;

      final fetched = await call('GET', '/sms/templates/$templateId',
          auth: apiKey);
      expect(fetched.status, 200);
      expect(fetched.body['text'], contains('{{name}}'));

      final updated = await call('PUT', '/sms/templates/$templateId',
          auth: apiKey, body: {
            'text': 'Hi {{name}}!',
          });
      expect(updated.status, 200);
      expect(updated.body['text'], 'Hi {{name}}!');

      final message = await call('POST', '/sms/messages', auth: apiKey, body: {
        'number': '+79991234567',
        'templateId': templateId,
        'variables': {'name': 'Anna'},
      });
      expect(message.status, 202);
      expect(message.body['text'], 'Hi Anna!');

      // Missing variable -> 400.
      final missing = await call('POST', '/sms/messages', auth: apiKey, body: {
        'number': '+79991234567',
        'templateId': templateId,
        'variables': <String, dynamic>{},
      });
      expect(missing.status, 400);

      final deleted = await call('DELETE', '/sms/templates/$templateId',
          auth: apiKey);
      expect(deleted.status, 200);
      final gone = await call('GET', '/sms/templates/$templateId',
          auth: apiKey);
      expect(gone.status, 404);
    });

    test('inbox list and single message', () async {
      await inboxStore.add(IncomingMessage(
        id: 'in_1',
        sender: '+79990001122',
        body: 'Hello inbox',
        receivedAt: DateTime.now().toUtc(),
      ));

      final list = await call('GET', '/sms/inbox', auth: apiKey);
      expect(list.status, 200);
      expect(list.body['total'], 1);
      final items = list.body['items'] as List;
      expect((items.single as Map)['body'], 'Hello inbox');

      final single = await call('GET', '/sms/inbox/in_1', auth: apiKey);
      expect(single.status, 200);
      expect(single.body['sender'], '+79990001122');

      final missing = await call('GET', '/sms/inbox/in_nope', auth: apiKey);
      expect(missing.status, 404);
    });

    test('channel reports desktop transport', () async {
      final resp = await call('GET', '/sms/channel', auth: apiKey);
      expect(resp.status, 200);
      expect(resp.body['transport'], 'desktop');
      expect(resp.body['ready'], true);
    });

    test('full API endpoints require authorization', () async {
      for (final path in [
        '/sms/channel',
        '/sms/inbox',
        '/sms/webhooks',
        '/sms/templates',
      ]) {
        final resp = await call('GET', path, auth: 'osms_wrong');
        expect(resp.status, 401, reason: path);
      }
      final events = await call(
          'GET', '/sms/messages/msg_x/events', auth: 'osms_wrong');
      expect(events.status, 401);
    });

    test('SSRF: private webhook URL rejected when not allowed', () async {
      // Separate server instance without the allowPrivate opt-in.
      final strict = SmsServer(
        store,
        logs.add,
        sender,
        address: InternetAddress.loopbackIPv4,
        messageStore: messageStore,
        webhookStore: webhookStore,
      );
      await strict.start(0);
      try {
        final client = HttpClient();
        final request = await client.openUrl(
            'POST',
            Uri.parse(
                'http://127.0.0.1:${strict.port}/sms/webhooks'));
        request.headers.contentType = ContentType.json;
        request.headers.set('authorization', 'Bearer $apiKey');
        request.write(jsonEncode({
          'url': 'http://192.168.1.1:8080/hook',
          'events': ['sms.delivered'],
        }));
        final response = await request.close();
        await response.transform(utf8.decoder).join();
        client.close();
        expect(response.statusCode, 400);
      } finally {
        await strict.stop();
      }
    });
  });
}
