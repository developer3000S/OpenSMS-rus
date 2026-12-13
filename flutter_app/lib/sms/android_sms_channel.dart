import 'dart:convert';
import 'package:flutter/services.dart';
import '../storage/inbox_store.dart';
import 'incoming_message.dart';
import 'sms_sender.dart';

/// Real Android SMS transport: invokes the `opensms/sms` MethodChannel
/// handled by MainActivity (android.telephony.SmsManager).
///
/// MethodChannel contract (`opensms/sms`):
/// - `sendSms(phone, message)` → bool (untracked, legacy endpoint)
/// - `sendSmsTracked(phone, message, trackingId)` →
///   `{accepted, trackable, error}`; delivery reports arrive via
///   broadcasts and are pulled with `pollDelivery`.
/// - `pollDelivery(trackingId)` → 'delivered' | 'undelivered' |
///   'failed' | null (still pending / unknown)
/// - `readInbox(limit)` → JSON string of
///   `[{id, sender, body, receivedAt}]` from the SMS provider
/// - `channelInfo()` → `{transport, ready, detail, model, hasTelephony,
///   sendSmsGranted, readSmsGranted, simState, operator, phoneType,
///   subscriptionId}`
const _channel = MethodChannel('opensms/sms');

/// Native -> Dart delivery reports (`opensms/sms-events` channel,
/// `deliveryReport` method with `{trackingId, outcome}`). Install the
/// handler in the main isolate (see `installDeliveryReportForwarder`);
/// the foreground-service isolate installs its own via
/// `installDeliveryReportHandler`. Polling remains as fallback.
const deliveryEventsChannel = MethodChannel('opensms/sms-events');

/// Signature for delivery-report callbacks: (trackingId, outcome).
/// [outcome] is one of 'delivered' | 'undelivered' | 'failed'.
typedef DeliveryReportCallback = void Function(
    String trackingId, String outcome);

/// Registers [callback] on the events channel. Returns immediately;
/// unknown methods/outcomes are ignored.
void installDeliveryReportHandler(DeliveryReportCallback callback) {
  deliveryEventsChannel.setMethodCallHandler((call) async {
    if (call.method != 'deliveryReport') return;
    final args = call.arguments;
    if (args is! Map) return;
    final trackingId = args['trackingId']?.toString() ?? '';
    final outcome = args['outcome']?.toString() ?? '';
    if (trackingId.isEmpty) return;
    if (outcome != 'delivered' &&
        outcome != 'undelivered' &&
        outcome != 'failed') {
      return;
    }
    callback(trackingId, outcome);
  });
}

Future<bool> sendSmsViaChannel(String phone, String message) async {
  try {
    final result = await _channel.invokeMethod<bool>('sendSms', {
      'phone': phone,
      'message': message,
    });
    return result == true;
  } on PlatformException catch (e) {
    // ignore: avoid_print
    print('SMS ❌ Failed: ${e.message}');
    return false;
  } catch (e) {
    // ignore: avoid_print
    print('SMS ❌ Failed: $e');
    return false;
  }
}

Future<Map<String, dynamic>> sendSmsTrackedViaChannel(
    String phone, String message, String trackingId) async {
  try {
    final result = await _channel
        .invokeMethod<Map<dynamic, dynamic>>('sendSmsTracked', {
      'phone': phone,
      'message': message,
      'trackingId': trackingId,
    });
    if (result == null) {
      return {'accepted': false, 'trackable': false, 'error': 'No result'};
    }
    return result.map((key, value) => MapEntry(key.toString(), value));
  } catch (e) {
    return {'accepted': false, 'trackable': false, 'error': e.toString()};
  }
}

Future<String?> pollDeliveryViaChannel(String trackingId) async {
  try {
    return await _channel.invokeMethod<String>('pollDelivery', {
      'trackingId': trackingId,
    });
  } catch (_) {
    return null;
  }
}

Future<Map<String, dynamic>> channelInfoViaChannel() async {
  final result =
      await _channel.invokeMethod<Map<dynamic, dynamic>>('channelInfo');
  if (result == null) return {};
  return result.map((key, value) => MapEntry(key.toString(), value));
}

/// Reads incoming SMS from the Android provider via the channel.
/// Returns an empty list when READ_SMS is not granted or on any error —
/// the server then simply serves what is already stored.
Future<List<IncomingMessage>> readInboxViaChannel({int limit = 200}) async {
  try {
    final raw = await _channel.invokeMethod<String>('readInbox', {
      'limit': limit,
    });
    if (raw == null || raw.isEmpty) return const [];
    final decoded = jsonDecode(raw);
    if (decoded is! List) return const [];
    final messages = <IncomingMessage>[];
    for (final entry in decoded) {
      if (entry is Map<String, dynamic>) {
        try {
          messages.add(IncomingMessage.fromJson(entry));
        } catch (_) {
          // skip malformed rows
        }
      }
    }
    return messages;
  } catch (_) {
    return const [];
  }
}

/// Merges provider messages into [store] without duplicating rows that
/// are already stored (keyed by sender + date + body). Used by the
/// `/sms/inbox` sync hook.
Future<void> syncInboxToStore(InboxStore store, {int limit = 200}) async {
  final fresh = await readInboxViaChannel(limit: limit);
  if (fresh.isEmpty) return;
  String key(IncomingMessage m) =>
      '${m.sender}|${m.receivedAt.toUtc().millisecondsSinceEpoch}|${m.body}';
  final known = store.all.map(key).toSet();
  final additions =
      fresh.where((m) => !known.contains(key(m))).toList();
  if (additions.isEmpty) return;
  final merged = [...store.all, ...additions];
  merged.sort((a, b) => a.receivedAt.compareTo(b.receivedAt));
  await store.replaceAll(merged);
}

SmsSender createPlatformSmsSender() => createSmsSender(
      androidSend: sendSmsViaChannel,
      androidSendTracked: sendSmsTrackedViaChannel,
      androidPollDelivery: pollDeliveryViaChannel,
      androidChannelInfo: channelInfoViaChannel,
    );
