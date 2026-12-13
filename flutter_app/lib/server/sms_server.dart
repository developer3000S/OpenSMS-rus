import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'package:shelf/shelf.dart';
import '../sms/phone_utils.dart';
import '../sms/sms_message.dart';
import '../sms/sms_sender.dart';
import '../sms/sms_text.dart';
import '../storage/config_store.dart';
import '../storage/inbox_store.dart';
import '../storage/message_store.dart';
import '../storage/template_store.dart';
import '../storage/webhook_store.dart';
import '../sms/webhook_subscription.dart';
import 'message_dispatcher.dart';
import 'webhook_dispatcher.dart';

typedef LogCallback = void Function(String message);

/// Shelf HTTP server — replaces the Python FastAPI app (`services/postApi.py`).
///
/// Endpoints:
/// - `POST /sms/`                        — legacy sync send → {"stat": bool}
/// - `POST /sms/messages`                — async create (queued/scheduled), idempotent
/// - `GET  /sms/messages`                — list with filters/pagination
/// - `GET  /sms/messages/{id}`           — single message + status
/// - `GET  /sms/messages/{id}/events`    — status transition history
/// - `POST /sms/messages/batch`          — partial-success batch create
/// - `POST /sms/messages/{id}/cancel`    — cancel a scheduled message
/// - `POST /sms/messages/{id}/retry`     — retry a failed/undelivered/cancelled one
/// - `POST /sms/validate`                — validate number/text without sending
/// - `GET  /sms/stats`                   — aggregated counters
/// - `GET  /sms/channel`                 — transport/SIM/modem readiness
/// - `GET  /sms/inbox`                   — incoming messages list
/// - `GET  /sms/inbox/{id}`              — single incoming message
/// - `POST /sms/webhooks`                — create a webhook subscription
/// - `GET  /sms/webhooks`                — list subscriptions
/// - `DELETE /sms/webhooks/{id}`         — remove a subscription
/// - `POST /sms/webhooks/{id}/test`      — send a test ping
/// - `GET  /sms/templates`               — list templates
/// - `POST /sms/templates`               — create a template
/// - `GET  /sms/templates/{id}`          — single template
/// - `PUT  /sms/templates/{id}`          — update a template
/// - `DELETE /sms/templates/{id}`        — delete a template
/// - `POST /control/`                    — internal passthrough, echoes the JSON body
/// - `GET  /docs`                        — minimal inline docs page (local UI uses it)
class SmsServer {
  HttpServer? _server;
  final ConfigStore _configStore;
  final LogCallback _log;
  final SmsSender _smsSender;

  /// Bind address. Defaults to all IPv4 interfaces (LAN access).
  /// Tests pass loopback explicitly.
  final InternetAddress address;

  /// Message persistence + dispatch queue. Optional: when null, only the
  /// legacy `POST /sms/` endpoint works.
  final MessageStore? messageStore;

  /// Incoming SMS store. Optional: when null, `/sms/inbox*` returns 501.
  final InboxStore? inboxStore;

  /// Refreshes [inboxStore] from the platform (Android SMS provider).
  /// Supplied by the app layer; null means "serve what is stored".
  final Future<void> Function()? inboxSync;

  /// Template store. Optional: when null, template routes return 501 and
  /// message creation from templates is rejected.
  final TemplateStore? templateStore;

  /// Webhook subscription store. Optional: when null, webhook routes
  /// return 501 and no notifications are sent.
  final WebhookStore? webhookStore;

  /// Allows webhook URLs pointing at private/loopback addresses.
  /// Production default is false (SSRF protection); tests opt in.
  final bool allowPrivateWebhooks;

  MessageDispatcher? _dispatcher;
  WebhookDispatcher? _webhooks;

  SmsServer(this._configStore, this._log, this._smsSender,
      {InternetAddress? address,
      this.messageStore,
      this.inboxStore,
      this.inboxSync,
      this.templateStore,
      this.webhookStore,
      this.allowPrivateWebhooks = false})
      : address = address ?? InternetAddress.anyIPv4;

  bool get isRunning => _server != null;
  int? get port => _server?.port;

  Future<void> start(int port) async {
    if (_server != null) return;
    final handler = const Pipeline()
        .addMiddleware(logRequests())
        .addHandler(_handleRequest);
    _server = await HttpServer.bind(address, port);

    // Bridge dart:io HttpServer to shelf handler, injecting the client IP
    // into the shelf request context (shelf itself doesn't expose it).
    _server!.listen((HttpRequest httpRequest) async {
      final bodyBytes = <int>[];
      await for (final chunk in httpRequest) {
        bodyBytes.addAll(chunk);
      }
      final shelfRequest = Request(
        httpRequest.method,
        httpRequest.requestedUri,
        headers: _convertHeaders(httpRequest.headers),
        body: bodyBytes,
        context: {
          'shelf.io.connection_info':
              _FakeConnectionInfo(httpRequest.connectionInfo),
        },
      );
      final response = await handler(shelfRequest);

      httpRequest.response.statusCode = response.statusCode;
      response.headers.forEach((name, value) {
        httpRequest.response.headers.set(name, value);
      });
      if (response.contentLength != null) {
        httpRequest.response.contentLength = response.contentLength!;
      }
      await for (final chunk in response.read()) {
        httpRequest.response.add(chunk);
      }
      await httpRequest.response.close();
    });

    _log('Shelf API server started on port $port');

    if (webhookStore != null) {
      _webhooks = WebhookDispatcher(webhookStore!, _log,
          allowPrivate: allowPrivateWebhooks);
    }

    if (messageStore != null) {
      _dispatcher = MessageDispatcher(
        messageStore!,
        _smsSender,
        _log,
        onTransition: _webhooks == null
            ? null
            : (message, detail) => _webhooks!.notify(message, detail),
      );
      await _dispatcher!.start();
    }
  }

  Map<String, String> _convertHeaders(HttpHeaders headers) {
    final result = <String, String>{};
    headers.forEach((name, values) {
      result[name.toLowerCase()] = values.join(', ');
    });
    return result;
  }

  /// Applies a native delivery report (push path). Returns true when the
  /// report changed the message status. No-op when the server/dispatcher
  /// is not running or the message is already terminal — polling covers
  /// those cases.
  Future<bool> applyDeliveryReport(String trackingId, String outcome) async {
    final dispatcher = _dispatcher;
    if (dispatcher == null) return false;
    final parsed = switch (outcome) {
      'delivered' => DeliveryOutcome.delivered,
      'undelivered' => DeliveryOutcome.undelivered,
      'failed' => DeliveryOutcome.failed,
      _ => null,
    };
    if (parsed == null) return false;
    return dispatcher.applyDeliveryReport(trackingId, parsed);
  }

  Future<void> stop() async {
    await _dispatcher?.stop();
    _dispatcher = null;
    if (_server == null) return;
    await _server!.close(force: true);
    _server = null;
    _log('Shelf API server stopped');
  }

  Future<Response> _handleRequest(Request request) async {
    final path = request.url.path;
    final segments = path.split('/').where((s) => s.isNotEmpty).toList();

    // Legacy sync endpoint.
    if (request.method == 'POST' && (path == 'sms/' || path == 'sms')) {
      return _handleSms(request);
    }
    if (request.method == 'POST' && (path == 'control/' || path == 'control')) {
      return _handleControl(request);
    }
    if (request.method == 'GET' && path == 'docs') {
      return Response.ok(
        '<!doctype html><html><head><title>OpenSMS API</title></head><body>'
        '<h1>OpenSMS API</h1>'
        '<p>POST /sms/ with {"number":"+1234567890","text":"Hello"} '
        'and header <code>Authorization: Bearer &lt;api-key&gt;</code>.</p>'
        '<p>Async API: POST /sms/messages, GET /sms/messages/{id}, '
        'GET /sms/messages/{id}/events, POST /sms/messages/batch, '
        'POST /sms/validate, GET /sms/stats, GET /sms/channel, '
        'GET /sms/inbox, /sms/webhooks, /sms/templates.</p>'
        '</body></html>',
        headers: {'content-type': 'text/html; charset=utf-8'},
      );
    }

    // Phase-1 async messages API (all Bearer-protected).
    if (segments.length >= 2 && segments[0] == 'sms' && segments[1] == 'messages') {
      return _handleMessagesApi(request, segments);
    }
    if (segments.length >= 2 && segments[0] == 'sms' && segments[1] == 'webhooks') {
      return _handleWebhooksApi(request, segments);
    }
    if (segments.length >= 2 && segments[0] == 'sms' && segments[1] == 'templates') {
      return _handleTemplatesApi(request, segments);
    }
    if (segments.length >= 2 && segments[0] == 'sms' && segments[1] == 'inbox') {
      return _handleInboxApi(request, segments);
    }
    if (request.method == 'GET' &&
        segments.length == 2 &&
        segments[0] == 'sms' &&
        segments[1] == 'channel') {
      return _handleChannel(request);
    }
    if (request.method == 'POST' &&
        segments.length == 2 &&
        segments[0] == 'sms' &&
        segments[1] == 'validate') {
      return _handleValidate(request);
    }
    if (request.method == 'GET' &&
        segments.length == 2 &&
        segments[0] == 'sms' &&
        segments[1] == 'stats') {
      return _handleStats(request);
    }
    return Response.notFound('Not Found');
  }

  /// Returns null when authorized, or a 401 [Response] otherwise.
  Future<Response?> _authorize(Request request) async {
    final clientIp = _clientIp(request);
    final authHeader = request.headers['authorization'] ?? '';
    final rawToken = authHeader.startsWith('Bearer ')
        ? authHeader.substring('Bearer '.length).trim()
        : '';

    final keys = await _configStore.getApiKeys();
    final hash = _configStore.hashApiKey(rawToken);
    final clientInfo = rawToken.isEmpty ? null : keys[hash];
    if (clientInfo == null) {
      _log('Authentication failed from IP: $clientIp');
      return Response(
        401,
        body: jsonEncode({'detail': 'Invalid or expired API key'}),
        headers: {'content-type': 'application/json'},
      );
    }
    _log('Authenticated request from: $clientIp');
    return null;
  }

  Response _json(int status, Object body) => Response(
        status,
        body: jsonEncode(body),
        headers: {'content-type': 'application/json'},
      );

  Future<Response> _handleSms(Request request) async {
    final denied = await _authorize(request);
    if (denied != null) return denied;

    final body = await request.readAsString();
    Map<String, dynamic> item;
    try {
      item = jsonDecode(body) as Map<String, dynamic>;
    } catch (_) {
      return Response(
        400,
        body: jsonEncode({'detail': 'Invalid JSON body'}),
        headers: {'content-type': 'application/json'},
      );
    }

    final validPhone = cleanAndValidatePhone(item['number']);
    if (validPhone == null) {
      _log('Invalid phone number: ${item['number']}');
      return Response(
        400,
        body: jsonEncode({'detail': 'Invalid phone number'}),
        headers: {'content-type': 'application/json'},
      );
    }

    final text = (item['text'] is String) ? item['text'] as String : '';
    final stat = await _smsSender.send(validPhone, text);
    if (stat) {
      _log('SMS dispatched to: $validPhone');
    } else {
      _log('SMS failed to: $validPhone');
    }

    return Response.ok(
      jsonEncode({'stat': stat}),
      headers: {'content-type': 'application/json'},
    );
  }

  Future<Response> _handleControl(Request request) async {
    final body = await request.readAsString();
    return Response.ok(body, headers: {'content-type': 'application/json'});
  }

  // ---------------- Phase-1 async messages API ----------------

  Future<Response> _handleMessagesApi(
      Request request, List<String> segments) async {
    final denied = await _authorize(request);
    if (denied != null) return denied;
    final store = messageStore;
    if (store == null) {
      return _json(501, {'detail': 'Messages API is not enabled'});
    }

    // POST /sms/messages/batch — must be checked before /{id}.
    if (request.method == 'POST' &&
        segments.length == 3 &&
        segments[2] == 'batch') {
      return _handleBatch(request, store);
    }
    // POST /sms/messages — create single.
    if (request.method == 'POST' && segments.length == 2) {
      return _handleCreateMessage(request, store);
    }
    // GET /sms/messages — list.
    if (request.method == 'GET' && segments.length == 2) {
      return _handleListMessages(request, store);
    }
    // GET /sms/messages/{id}/events
    if (request.method == 'GET' &&
        segments.length == 4 &&
        segments[3] == 'events') {
      return _handleMessageEvents(store, segments[2]);
    }
    // GET /sms/messages/{id}
    if (request.method == 'GET' && segments.length == 3) {
      final message = store.byId(segments[2]);
      if (message == null) return _json(404, {'detail': 'Message not found'});
      return _json(200, message.toJson());
    }
    // POST /sms/messages/{id}/cancel
    if (request.method == 'POST' &&
        segments.length == 4 &&
        segments[3] == 'cancel') {
      return _handleCancel(request, store, segments[2]);
    }
    // POST /sms/messages/{id}/retry
    if (request.method == 'POST' &&
        segments.length == 4 &&
        segments[3] == 'retry') {
      return _handleRetry(request, store, segments[2]);
    }
    return Response.notFound('Not Found');
  }

  Future<Map<String, dynamic>?> _readJsonObject(Request request) async {
    final body = await request.readAsString();
    try {
      final decoded = jsonDecode(body);
      if (decoded is Map<String, dynamic>) return decoded;
    } catch (_) {
      return null;
    }
    return null;
  }

  String _newMessageId() {
    const chars = '0123456789abcdefghijklmnopqrstuvwxyz';
    final r = Random.secure();
    final suffix = List.generate(20, (_) => chars[r.nextInt(chars.length)]).join();
    return 'msg_$suffix';
  }

  /// Shared create logic for single + batch. Returns (message, errorDetail).
  Future<({SmsMessage? message, String? error})> _enqueue(
    MessageStore store,
    Map<String, dynamic> item, {
    String? retryOf,
  }) async {
    final validPhone = cleanAndValidatePhone(item['number']);
    if (validPhone == null) {
      return (message: null, error: 'Invalid phone number');
    }
    // Text source: direct `text`, or rendered from `templateId`.
    var text = item['text'];
    if (text is! String || text.isEmpty) {
      final rendered = _renderText(item);
      if (rendered.value == null) {
        return (message: null, error: rendered.error);
      }
      text = rendered.value!;
    }

    final clientRequestId = item['clientRequestId'] as String?;
    if (clientRequestId != null && clientRequestId.isNotEmpty) {
      final existing = store.byClientRequestId(clientRequestId);
      if (existing != null) {
        return (message: existing, error: null); // idempotent replay
      }
    }

    DateTime? sendAt;
    final rawSendAt = item['sendAt'];
    if (rawSendAt != null) {
      if (rawSendAt is! String) {
        return (message: null, error: 'Field "sendAt" must be an ISO8601 string');
      }
      final parsed = DateTime.tryParse(rawSendAt);
      if (parsed == null) {
        return (message: null, error: 'Invalid "sendAt" timestamp');
      }
      sendAt = parsed.toUtc();
    }

    final now = DateTime.now().toUtc();
    final scheduled = sendAt != null && sendAt.isAfter(now);
    final info = analyzeSmsText(text);

    final message = SmsMessage(
      id: _newMessageId(),
      clientRequestId: clientRequestId,
      number: validPhone,
      text: text,
      status: scheduled ? SmsMessage.statusScheduled : SmsMessage.statusQueued,
      segments: info.segments,
      encoding: info.encoding,
      createdAt: now,
      sendAt: sendAt,
      retryOf: retryOf,
    );
    await store.add(message);
    unawaited(_dispatcher?.kick());
    return (message: message, error: null);
  }

  /// Resolves the `templateId` + `variables` form of a message body into
  /// plain text. Direct `text` (when present) takes precedence.
  ({String? value, String? error}) _renderText(Map<String, dynamic> item) {
    final templateId = item['templateId'];
    if (templateId is! String || templateId.isEmpty) {
      return (value: null, error: 'Field "text" is required');
    }
    final templates = templateStore;
    if (templates == null) {
      return (
        value: null,
        error: 'Templates API is not enabled'
      );
    }
    final template = templates.byId(templateId);
    if (template == null) {
      return (value: null, error: 'Template not found');
    }
    final rawVariables = item['variables'];
    final variables = <String, dynamic>{};
    if (rawVariables is Map) {
      rawVariables.forEach((key, value) {
        variables[key.toString()] = value;
      });
    }
    final rendered = template.render(variables);
    if (rendered == null || rendered.isEmpty) {
      return (
        value: null,
        error: 'Missing template variable'
      );
    }
    return (value: rendered, error: null);
  }

  Future<Response> _handleCreateMessage(Request request, MessageStore store) async {
    final item = await _readJsonObject(request);
    if (item == null) return _json(400, {'detail': 'Invalid JSON body'});
    final created = await _enqueue(store, item);
    if (created.message == null) {
      return _json(400, {'detail': created.error});
    }
    return _json(202, created.message!.toJson());
  }

  Future<Response> _handleBatch(Request request, MessageStore store) async {
    final body = await _readJsonObject(request);
    if (body == null) return _json(400, {'detail': 'Invalid JSON body'});
    final rawList = body['messages'];
    if (rawList is! List || rawList.isEmpty) {
      return _json(400, {'detail': 'Field "messages" must be a non-empty array'});
    }
    final results = <Map<String, dynamic>>[];
    for (final entry in rawList) {
      if (entry is! Map<String, dynamic>) {
        results.add({'status': 'rejected', 'error': 'Message must be an object'});
        continue;
      }
      final created = await _enqueue(store, entry);
      if (created.message == null) {
        results.add({
          'clientRequestId': entry['clientRequestId'],
          'status': 'rejected',
          'error': created.error,
        });
      } else {
        results.add({
          'clientRequestId': created.message!.clientRequestId,
          'id': created.message!.id,
          'status': created.message!.status,
          'error': null,
        });
      }
    }
    return _json(202, {'results': results});
  }

  int _queryInt(Map<String, String> query, String key, int fallback) {
    final v = int.tryParse(query[key] ?? '');
    return v ?? fallback;
  }

  Response _handleListMessages(Request request, MessageStore store) {
    final query = request.url.queryParameters;
    final status = query['status'];
    final numberRaw = query['number'];
    final number = numberRaw != null ? cleanAndValidatePhone(numberRaw) : null;
    final from = query['from'] != null ? DateTime.tryParse(query['from']!) : null;
    final to = query['to'] != null ? DateTime.tryParse(query['to']!) : null;
    var limit = _queryInt(query, 'limit', 50);
    if (limit < 1) limit = 1;
    if (limit > 500) limit = 500;
    var offset = _queryInt(query, 'offset', 0);
    if (offset < 0) offset = 0;

    final page = store.list(
      status: status,
      number: number,
      from: from,
      to: to,
      limit: limit,
      offset: offset,
    );
    return _json(200, {
      'items': page.items.map((m) => m.toJson()).toList(),
      'total': page.total,
      'limit': limit,
      'offset': offset,
    });
  }

  Response _handleMessageEvents(MessageStore store, String id) {
    final message = store.byId(id);
    if (message == null) return _json(404, {'detail': 'Message not found'});
    return _json(200, {
      'id': message.id,
      'status': message.status,
      'events': message.events.map((e) => e.toJson()).toList(),
    });
  }

  Future<Response> _handleCancel(
      Request request, MessageStore store, String id) async {
    final message = store.byId(id);
    if (message == null) return _json(404, {'detail': 'Message not found'});
    if (message.status != SmsMessage.statusScheduled) {
      return _json(409, {
        'detail': 'Only scheduled messages can be cancelled',
        'status': message.status,
      });
    }
    await _notifyTransition(store, message, SmsMessage.statusCancelled);
    return _json(200, message.toJson());
  }

  /// Applies a status transition through the store and fires the same
  /// webhook fan-out the dispatcher uses.
  Future<void> _notifyTransition(
      MessageStore store, SmsMessage message, String newStatus,
      {String? detail}) async {
    await store.transition(
      message,
      newStatus,
      detail: detail,
      onTransition: _dispatcher?.transitionListener,
    );
  }

  Future<Response> _handleRetry(
      Request request, MessageStore store, String id) async {
    final original = store.byId(id);
    if (original == null) return _json(404, {'detail': 'Message not found'});
    const retryable = {
      SmsMessage.statusFailed,
      SmsMessage.statusUndelivered,
      SmsMessage.statusCancelled,
    };
    if (!retryable.contains(original.status)) {
      return _json(409, {
        'detail': 'Only failed, undelivered or cancelled messages can be retried',
        'status': original.status,
      });
    }
    final created = await _enqueue(store, {
      'number': original.number,
      'text': original.text,
    }, retryOf: original.id);
    if (created.message == null) {
      return _json(400, {'detail': created.error});
    }
    return _json(202, created.message!.toJson());
  }

  Future<Response> _handleValidate(Request request) async {
    final denied = await _authorize(request);
    if (denied != null) return denied;
    final item = await _readJsonObject(request);
    if (item == null) return _json(400, {'detail': 'Invalid JSON body'});

    final errors = <String>[];
    final validPhone = cleanAndValidatePhone(item['number']);
    if (validPhone == null) errors.add('Invalid phone number');

    var text = item['text'];
    if (text is! String || text.isEmpty) {
      final rendered = _renderText(item);
      if (rendered.value == null) {
        errors.add(rendered.error ?? 'Field "text" is required');
      } else {
        text = rendered.value!;
      }
    }
    final info = text is String && text.isNotEmpty
        ? analyzeSmsText(text)
        : null;

    return _json(200, {
      'valid': errors.isEmpty,
      'number': validPhone,
      'errors': errors,
      'characters': info?.characters ?? 0,
      'encoding': info?.encoding ?? 'GSM-7',
      'segments': info?.segments ?? 0,
    });
  }

  Future<Response> _handleStats(Request request) async {
    final denied = await _authorize(request);
    if (denied != null) return denied;
    final store = messageStore;
    if (store == null) {
      return _json(501, {'detail': 'Stats API is not enabled'});
    }
    final query = request.url.queryParameters;
    final from = query['from'] != null ? DateTime.tryParse(query['from']!) : null;
    final to = query['to'] != null ? DateTime.tryParse(query['to']!) : null;

    final counts = <String, int>{
      for (final s in SmsMessage.allStatuses) s: 0,
    };
    var total = 0;
    var segments = 0;
    for (final m in store.all) {
      if (from != null && m.createdAt.isBefore(from.toUtc())) continue;
      if (to != null && m.createdAt.isAfter(to.toUtc())) continue;
      total++;
      segments += m.segments;
      counts[m.status] = (counts[m.status] ?? 0) + 1;
    }
    return _json(200, {
      'from': from?.toUtc().toIso8601String(),
      'to': to?.toUtc().toIso8601String(),
      'total': total,
      'scheduled': counts[SmsMessage.statusScheduled] ?? 0,
      'queued': counts[SmsMessage.statusQueued] ?? 0,
      'dispatched': counts[SmsMessage.statusDispatched] ?? 0,
      'delivered': counts[SmsMessage.statusDelivered] ?? 0,
      'failed': counts[SmsMessage.statusFailed] ?? 0,
      'undelivered': counts[SmsMessage.statusUndelivered] ?? 0,
      'cancelled': counts[SmsMessage.statusCancelled] ?? 0,
      'segments': segments,
    });
  }

  // ---------------- Webhooks API ----------------

  String _newWebhookId() {
    const chars = '0123456789abcdefghijklmnopqrstuvwxyz';
    final r = Random.secure();
    final suffix =
        List.generate(16, (_) => chars[r.nextInt(chars.length)]).join();
    return 'whk_$suffix';
  }

  /// Fixed vocabulary of subscribable events.
  static const webhookEvents = [
    'sms.scheduled',
    'sms.queued',
    'sms.sending',
    'sms.dispatched',
    'sms.delivered',
    'sms.undelivered',
    'sms.failed',
    'sms.cancelled',
  ];

  Future<Response> _handleWebhooksApi(
      Request request, List<String> segments) async {
    final denied = await _authorize(request);
    if (denied != null) return denied;
    final store = webhookStore;
    if (store == null) {
      return _json(501, {'detail': 'Webhooks API is not enabled'});
    }

    // POST /sms/webhooks — create subscription.
    if (request.method == 'POST' && segments.length == 2) {
      return _handleCreateWebhook(request, store);
    }
    // GET /sms/webhooks — list subscriptions.
    if (request.method == 'GET' && segments.length == 2) {
      return _json(200, {
        'items': store.all.map((s) => s.toJson()).toList(),
        'total': store.all.length,
      });
    }
    // POST /sms/webhooks/{id}/test
    if (request.method == 'POST' &&
        segments.length == 4 &&
        segments[3] == 'test') {
      return _handleTestWebhook(store, segments[2]);
    }
    // DELETE /sms/webhooks/{id}
    if (request.method == 'DELETE' && segments.length == 3) {
      final removed = await store.delete(segments[2]);
      if (!removed) return _json(404, {'detail': 'Webhook not found'});
      return _json(200, {'deleted': segments[2]});
    }
    return Response.notFound('Not Found');
  }

  Future<Response> _handleCreateWebhook(
      Request request, WebhookStore store) async {
    final item = await _readJsonObject(request);
    if (item == null) return _json(400, {'detail': 'Invalid JSON body'});
    final url = item['url'];
    if (url is! String || url.isEmpty) {
      return _json(400, {'detail': 'Field "url" is required'});
    }
    final eventsRaw = item['events'];
    final events = <String>[];
    if (eventsRaw != null) {
      if (eventsRaw is! List) {
        return _json(400, {'detail': 'Field "events" must be an array'});
      }
      for (final e in eventsRaw) {
        if (e is! String || !webhookEvents.contains(e)) {
          return _json(400, {'detail': 'Unknown webhook event: $e'});
        }
        events.add(e);
      }
    }
    final secret = item['secret'];
    if (secret != null && secret is! String) {
      return _json(400, {'detail': 'Field "secret" must be a string'});
    }
    final activeRaw = item['active'];
    if (activeRaw != null && activeRaw is! bool) {
      return _json(400, {'detail': 'Field "active" must be a boolean'});
    }

    final dispatcher = _webhooks ??
        WebhookDispatcher(store, _log, allowPrivate: allowPrivateWebhooks);
    final invalid = await dispatcher.validateUrl(url);
    if (invalid != null) {
      return _json(400, {'detail': invalid});
    }

    final subscription = WebhookSubscription(
      id: _newWebhookId(),
      url: url,
      events: events,
      secret: secret as String?,
      active: activeRaw as bool? ?? true,
      createdAt: DateTime.now().toUtc(),
    );
    await store.add(subscription);
    _log('Webhook subscription created: ${subscription.id} -> $url');
    return _json(201, subscription.toJson());
  }

  Future<Response> _handleTestWebhook(
      WebhookStore store, String id) async {
    final subscription = store.byId(id);
    if (subscription == null) {
      return _json(404, {'detail': 'Webhook not found'});
    }
    final dispatcher = _webhooks ??
        WebhookDispatcher(store, _log, allowPrivate: allowPrivateWebhooks);
    final result = await dispatcher.testSubscription(subscription);
    return _json(200, {
      'id': id,
      'ok': result.ok,
      'status': result.statusCode,
      'attempts': result.attempts,
      'error': result.error,
    });
  }

  // ---------------- Templates API ----------------

  Future<Response> _handleTemplatesApi(
      Request request, List<String> segments) async {
    final denied = await _authorize(request);
    if (denied != null) return denied;
    final store = templateStore;
    if (store == null) {
      return _json(501, {'detail': 'Templates API is not enabled'});
    }

    // GET /sms/templates — list.
    if (request.method == 'GET' && segments.length == 2) {
      return _json(200, {
        'items': store.all.map((t) => t.toJson()).toList(),
        'total': store.all.length,
      });
    }
    // POST /sms/templates — create.
    if (request.method == 'POST' && segments.length == 2) {
      final item = await _readJsonObject(request);
      if (item == null) return _json(400, {'detail': 'Invalid JSON body'});
      final text = item['text'];
      if (text is! String || text.isEmpty) {
        return _json(400, {'detail': 'Field "text" is required'});
      }
      final created = await store.add(text);
      return _json(201, created.toJson());
    }
    // GET / PUT / DELETE /sms/templates/{id}
    if (segments.length == 3) {
      final id = segments[2];
      if (request.method == 'GET') {
        final template = store.byId(id);
        if (template == null) {
          return _json(404, {'detail': 'Template not found'});
        }
        return _json(200, template.toJson());
      }
      if (request.method == 'PUT') {
        final item = await _readJsonObject(request);
        if (item == null) return _json(400, {'detail': 'Invalid JSON body'});
        final text = item['text'];
        if (text is! String || text.isEmpty) {
          return _json(400, {'detail': 'Field "text" is required'});
        }
        final updated = await store.update(id, text);
        if (updated == null) {
          return _json(404, {'detail': 'Template not found'});
        }
        return _json(200, updated.toJson());
      }
      if (request.method == 'DELETE') {
        final removed = await store.delete(id);
        if (!removed) return _json(404, {'detail': 'Template not found'});
        return _json(200, {'deleted': id});
      }
    }
    return Response.notFound('Not Found');
  }

  // ---------------- Inbox API ----------------

  Future<Response> _handleInboxApi(
      Request request, List<String> segments) async {
    final denied = await _authorize(request);
    if (denied != null) return denied;
    final store = inboxStore;
    if (store == null) {
      return _json(501, {'detail': 'Inbox API is not enabled'});
    }

    final sync = inboxSync;
    if (sync != null) {
      try {
        await sync();
      } catch (e) {
        _log('Inbox sync failed: $e');
      }
    }

    // GET /sms/inbox — list.
    if (request.method == 'GET' && segments.length == 2) {
      final query = request.url.queryParameters;
      final senderRaw = query['sender'];
      final sender =
          senderRaw != null ? cleanAndValidatePhone(senderRaw) : null;
      final from =
          query['from'] != null ? DateTime.tryParse(query['from']!) : null;
      final to = query['to'] != null ? DateTime.tryParse(query['to']!) : null;
      var limit = _queryInt(query, 'limit', 50);
      if (limit < 1) limit = 1;
      if (limit > 500) limit = 500;
      var offset = _queryInt(query, 'offset', 0);
      if (offset < 0) offset = 0;

      final page = store.list(
        sender: sender ?? senderRaw,
        from: from,
        to: to,
        limit: limit,
        offset: offset,
      );
      return _json(200, {
        'items': page.items.map((m) => m.toJson()).toList(),
        'total': page.total,
        'limit': limit,
        'offset': offset,
      });
    }
    // GET /sms/inbox/{id}
    if (request.method == 'GET' && segments.length == 3) {
      final message = store.byId(segments[2]);
      if (message == null) {
        return _json(404, {'detail': 'Inbox message not found'});
      }
      return _json(200, message.toJson());
    }
    return Response.notFound('Not Found');
  }

  // ---------------- Channel API ----------------

  Future<Response> _handleChannel(Request request) async {
    final denied = await _authorize(request);
    if (denied != null) return denied;
    final info = await resolveChannelInfo(_smsSender);
    return _json(200, info.toJson());
  }

  String _clientIp(Request request) {
    final info = request.context['shelf.io.connection_info'];
    if (info is _FakeConnectionInfo) {
      return info.remoteAddress?.address ?? 'unknown';
    }
    return 'unknown';
  }
}

/// Adapts dart:io's HttpConnectionInfo to the `shelf.io` context key
/// (`shelf.io.connection_info`), mirroring what `shelf_io.serve` injects.
class _FakeConnectionInfo {
  final HttpConnectionInfo? _inner;
  _FakeConnectionInfo(this._inner);

  InternetAddress? get remoteAddress => _inner?.remoteAddress;
  int? get remotePort => _inner?.remotePort;
}
