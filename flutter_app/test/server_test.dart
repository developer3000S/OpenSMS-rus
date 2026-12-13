import 'dart:convert';
import 'dart:io';
import 'package:test/test.dart';
import 'package:flutter_app/server/sms_server.dart';
import 'package:flutter_app/sms/sms_sender.dart';
import 'package:flutter_app/storage/config_store.dart';

/// Minimal in-memory ConfigStore replacement is avoided: ConfigStore uses
/// path_provider (platform channel), so for this test we subclass and
/// override the file-backed bits.
class _TestConfigStore extends ConfigStore {
  final Map<String, dynamic> _keys = {};
  final Map<String, dynamic> _config = {
    'app': 'opensms',
    'port': 9292,
    'boot': false,
    'permissions': false,
  };

  String _lastRawKey = '';
  String get lastRawKey => _lastRawKey;

  @override
  Future<Map<String, dynamic>> getConfig() async => _config;

  @override
  Future<void> saveConfig(Map<String, dynamic> config) async =>
      _config.addAll(config);

  @override
  Future<Map<String, dynamic>> getApiKeys() async => _keys;

  @override
  Future<String> generateNewApiKey() async {
    // Use a known raw key so the test can authenticate deterministically.
    _lastRawKey = 'osms_testkey1234567890';
    _keys[hashApiKey(_lastRawKey)] = {
      'name': 'opensms',
      'scopes': ['sms:write'],
    };
    return _lastRawKey;
  }
}

void main() {
  group('SmsServer HTTP contract', () {
    late _TestConfigStore store;
    late SmsServer server;
    late String apiKey;

    setUp(() async {
      store = _TestConfigStore();
      apiKey = await store.generateNewApiKey();
      final logs = <String>[];
      server = SmsServer(store, logs.add, DesktopSmsSender(),
          address: InternetAddress.loopbackIPv4);
      await server.start(0); // ephemeral port
    });

    tearDown(() async {
      await server.stop();
    });

    Future<HttpClientResponse> post(
      String path,
      Map<String, dynamic> body, {
      String? auth,
    }) async {
      final client = HttpClient();
      final request = await client.post('127.0.0.1', server.port!, path);
      request.headers.contentType = ContentType.json;
      if (auth != null) request.headers.set('authorization', 'Bearer $auth');
      request.write(jsonEncode(body));
      final response = await request.close();
      client.close();
      return response;
    }

    test('valid request returns stat=true on desktop stub', () async {
      final resp = await post('/sms/', {
        'number': '+14155552671',
        'text': 'Hello from OpenSMS API!',
      }, auth: apiKey);
      expect(resp.statusCode, 200);
      final body = jsonDecode(await resp.transform(utf8.decoder).join());
      expect(body, {'stat': true});
    });

    test('missing/invalid key returns 401', () async {
      final resp = await post('/sms/', {
        'number': '+14155552671',
        'text': 'hi',
      }, auth: 'osms_wrong_key');
      expect(resp.statusCode, 401);
    });

    test('invalid phone returns 400', () async {
      final resp = await post('/sms/', {
        'number': '12345',
        'text': 'hi',
      }, auth: apiKey);
      expect(resp.statusCode, 400);
    });

    test('phone with spaces/dashes is cleaned and accepted', () async {
      final resp = await post('/sms/', {
        'number': '+1 (415) 555-2671',
        'text': 'hi',
      }, auth: apiKey);
      expect(resp.statusCode, 200);
    });
  });
}
