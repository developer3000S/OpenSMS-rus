import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:crypto/crypto.dart';
import '../sms/sms_message.dart';
import '../sms/webhook_subscription.dart';
import '../storage/webhook_store.dart';

typedef WebhookLog = void Function(String message);

/// Outcome of one webhook delivery attempt sequence.
class WebhookDeliveryResult {
  final bool ok;
  final int? statusCode;
  final int attempts;
  final String? error;

  const WebhookDeliveryResult({
    required this.ok,
    this.statusCode,
    required this.attempts,
    this.error,
  });
}

/// Delivers webhook events to subscriber URLs.
///
/// Security posture (LAN-first gateway, so this is deliberately strict):
/// - only `http`/`https` URLs;
/// - private/loopback/link-local destinations are rejected unless
///   [allowPrivate] is set (loopback is allowed in tests via the flag);
/// - hostnames are resolved and *every* resolved address is checked,
///   which blocks DNS-rebinding to a private address at validation time;
/// - deliveries time out and retry with backoff, bounded attempts;
/// - when a subscription has a secret, the body is signed with
///   HMAC-SHA256 in the `X-OpenSMS-Signature` header.
class WebhookDispatcher {
  final WebhookStore _store;
  final WebhookLog _log;
  final bool allowPrivate;

  /// Injectable for tests; defaults to real DNS resolution.
  final Future<List<InternetAddress>> Function(String host) _resolve;

  static const maxAttempts = 3;
  static const requestTimeout = Duration(seconds: 5);

  WebhookDispatcher(
    this._store,
    this._log, {
    this.allowPrivate = false,
    Future<List<InternetAddress>> Function(String host)? resolver,
  }) : _resolve = resolver ?? InternetAddress.lookup;

  /// Validates a candidate webhook URL. Returns an error detail string,
  /// or null when the URL is acceptable.
  Future<String?> validateUrl(String url) async {
    Uri uri;
    try {
      uri = Uri.parse(url);
    } catch (_) {
      return 'Invalid URL';
    }
    if (uri.scheme != 'http' && uri.scheme != 'https') {
      return 'URL scheme must be http or https';
    }
    if (uri.host.isEmpty) return 'URL must contain a host';
    if (allowPrivate) return null;

    final host = uri.host;
    // Literal IP in the URL: check it directly.
    final literal = InternetAddress.tryParse(host);
    if (literal != null) {
      return _isBlockedAddress(literal)
          ? 'URL host is a private or reserved address'
          : null;
    }
    List<InternetAddress> addresses;
    try {
      addresses = await _resolve(host);
    } catch (_) {
      return 'Could not resolve URL host';
    }
    if (addresses.isEmpty) return 'Could not resolve URL host';
    for (final address in addresses) {
      if (_isBlockedAddress(address)) {
        return 'URL host resolves to a private or reserved address';
      }
    }
    return null;
  }

  bool _isBlockedAddress(InternetAddress address) {
    if (address.isLoopback) return true;
    if (address.type == InternetAddressType.IPv4) {
      final octets = address.rawAddress;
      if (octets.length != 4) return false;
      final a = octets[0];
      final b = octets[1];
      if (a == 10) return true; // 10.0.0.0/8
      if (a == 127) return true; // 127.0.0.0/8
      if (a == 172 && b >= 16 && b <= 31) return true; // 172.16.0.0/12
      if (a == 192 && b == 168) return true; // 192.168.0.0/16
      if (a == 169 && b == 254) return true; // link-local
      if (a == 0) return true; // "this network"
      return false;
    }
    // IPv6: loopback handled above; check unique-local/link-local prefixes.
    final raw = address.rawAddress;
    if (raw.length == 16) {
      if ((raw[0] & 0xfe) == 0xfc) return true; // fc00::/7 unique local
      if (raw[0] == 0xfe && (raw[1] & 0xc0) == 0x80) return true; // fe80::/10
    }
    return false;
  }

  /// Fans one message transition out to all matching subscriptions.
  /// Fire-and-forget from the caller's perspective; never throws.
  Future<void> notify(SmsMessage message, String? detail) async {
    final event = 'sms.${message.status}';
    final targets = _store.forEvent(event);
    if (targets.isEmpty) return;
    final payload = {
      'event': event,
      'timestamp': DateTime.now().toUtc().toIso8601String(),
      'message': message.toJson(),
      'detail': detail,
    };
    for (final sub in targets) {
      unawaited(_deliver(sub, payload).then((result) {
        if (result.ok) {
          _log('Webhook ${sub.id} delivered (${result.statusCode})');
        } else {
          _log('Webhook ${sub.id} failed after ${result.attempts} '
              'attempts: ${result.error ?? result.statusCode}');
        }
      }).catchError((Object e) {
        _log('Webhook ${sub.id} error: $e');
      }));
    }
  }

  /// Sends an explicit test ping to one subscription.
  Future<WebhookDeliveryResult> testSubscription(WebhookSubscription sub) {
    final payload = {
      'event': 'sms.test',
      'timestamp': DateTime.now().toUtc().toIso8601String(),
      'message': null,
      'detail': 'OpenSMS webhook test ping',
    };
    return _deliver(sub, payload);
  }

  Future<WebhookDeliveryResult> _deliver(
      WebhookSubscription sub, Map<String, dynamic> payload) async {
    final body = jsonEncode(payload);
    String? lastError;
    int? lastStatus;
    for (var attempt = 1; attempt <= maxAttempts; attempt++) {
      // Re-validate on every attempt: closes the DNS-rebinding window
      // between subscription creation and delivery.
      final invalid = await validateUrl(sub.url);
      if (invalid != null) {
        return WebhookDeliveryResult(
            ok: false, attempts: attempt - 1, error: invalid);
      }
      final client = HttpClient();
      client.connectionTimeout = requestTimeout;
      try {
        final uri = Uri.parse(sub.url);
        final request = await client.postUrl(uri).timeout(requestTimeout);
        request.headers.contentType = ContentType.json;
        request.headers.set('X-OpenSMS-Event', payload['event'] as String);
        final secret = sub.secret;
        if (secret != null && secret.isNotEmpty) {
          final signature =
              Hmac(sha256, utf8.encode(secret)).convert(utf8.encode(body));
          request.headers
              .set('X-OpenSMS-Signature', 'sha256=${signature.toString()}');
        }
        request.write(body);
        final response = await request.close().timeout(requestTimeout);
        lastStatus = response.statusCode;
        // Drain the body so the connection can be reused/closed cleanly.
        await response.drain<void>().catchError((_) {});
        if (response.statusCode >= 200 && response.statusCode < 300) {
          client.close();
          return WebhookDeliveryResult(
              ok: true, statusCode: lastStatus, attempts: attempt);
        }
        lastError = 'HTTP ${response.statusCode}';
      } catch (e) {
        lastError = e.toString();
      } finally {
        client.close(force: true);
      }
      if (attempt < maxAttempts) {
        await Future<void>.delayed(Duration(milliseconds: 200 * attempt));
      }
    }
    return WebhookDeliveryResult(
        ok: false, statusCode: lastStatus, attempts: maxAttempts,
        error: lastError);
  }
}
