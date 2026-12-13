import 'dart:io';

/// Delivery outcome reported back by a transport for a tracked send.
enum DeliveryOutcome { delivered, undelivered, failed }

/// Result of a tracked send attempt.
class SendResult {
  /// True when the transport accepted the message for sending.
  final bool accepted;

  /// True when this transport can report delivery status at all
  /// (Android SmsManager with sent/delivered PendingIntents). Desktop
  /// stub and plain AT transports return false — the message then stays
  /// in `dispatched`, exactly like the Phase-1 behavior.
  final bool trackable;

  /// Immediate error detail when [accepted] is false.
  final String? error;

  const SendResult({
    required this.accepted,
    this.trackable = false,
    this.error,
  });

  const SendResult.dispatched() : this(accepted: true);
  const SendResult.failed([String? error])
      : this(accepted: false, error: error);
}

/// Transport information for `GET /sms/channel`.
class ChannelInfo {
  final String transport; // 'android' | 'desktop'
  final bool ready;
  final String? detail;
  final Map<String, dynamic> extra;

  const ChannelInfo({
    required this.transport,
    required this.ready,
    this.detail,
    this.extra = const {},
  });

  Map<String, dynamic> toJson() => {
        'transport': transport,
        'ready': ready,
        'detail': detail,
        ...extra,
      };
}

/// Abstraction over the SMS transport, mirroring the Python `send_sms()`.
/// Kept free of Flutter imports so the server logic stays testable with
/// plain Dart (`dart test`).
abstract class SmsSender {
  /// Legacy untracked send (used by `POST /sms/`, which stays synchronous).
  Future<bool> send(String phone, String message);

  /// Tracked send used by the async messages API. Default implementation
  /// delegates to [send] and reports `trackable: false`, which preserves
  /// the Phase-1 semantics (message ends in `dispatched`).
  Future<SendResult> sendTracked(
      String phone, String message, String trackingId) async {
    final ok = await send(phone, message);
    return ok ? const SendResult.dispatched() : const SendResult.failed();
  }

  /// One delivery-report poll for a previously tracked send. Returns null
  /// while the outcome is still unknown. The default (untrackable)
  /// implementation never reports.
  Future<DeliveryOutcome?> pollDelivery(String trackingId) async => null;

  /// Transport status for `GET /sms/channel`.
  ChannelInfo channelInfo() => const ChannelInfo(
        transport: 'unknown',
        ready: true,
      );
}

/// Android: delegates to native code in MainActivity via a MethodChannel
/// implemented in `android_sms_channel.dart` (Flutter import lives there).
class AndroidSmsSender implements SmsSender {
  final Future<bool> Function(String phone, String message) _sendViaChannel;
  final Future<Map<String, dynamic>> Function(
      String phone, String message, String trackingId)? _sendTrackedViaChannel;
  final Future<String?> Function(String trackingId)? _pollDeliveryViaChannel;
  final Future<Map<String, dynamic>> Function()? _channelInfoViaChannel;

  Future<Map<String, dynamic>> Function()? get channelInfoViaChannel =>
      _channelInfoViaChannel;

  AndroidSmsSender(
    this._sendViaChannel, {
    Future<Map<String, dynamic>> Function(
            String phone, String message, String trackingId)?
        sendTrackedViaChannel,
    Future<String?> Function(String trackingId)? pollDeliveryViaChannel,
    Future<Map<String, dynamic>> Function()? channelInfoViaChannel,
  })  : _sendTrackedViaChannel = sendTrackedViaChannel,
        _pollDeliveryViaChannel = pollDeliveryViaChannel,
        _channelInfoViaChannel = channelInfoViaChannel;

  @override
  Future<bool> send(String phone, String message) =>
      _sendViaChannel(phone, message);

  @override
  Future<SendResult> sendTracked(
      String phone, String message, String trackingId) async {
    final channel = _sendTrackedViaChannel;
    if (channel == null) {
      final ok = await _sendViaChannel(phone, message);
      return ok ? const SendResult.dispatched() : const SendResult.failed();
    }
    try {
      final result =
          await channel(phone, message, trackingId);
      return SendResult(
        accepted: result['accepted'] == true,
        trackable: result['trackable'] == true,
        error: result['error'] as String?,
      );
    } catch (e) {
      return SendResult.failed(e.toString());
    }
  }

  @override
  Future<DeliveryOutcome?> pollDelivery(String trackingId) async {
    final channel = _pollDeliveryViaChannel;
    if (channel == null) return null;
    try {
      final raw = await channel(trackingId);
      return switch (raw) {
        'delivered' => DeliveryOutcome.delivered,
        'undelivered' => DeliveryOutcome.undelivered,
        'failed' => DeliveryOutcome.failed,
        _ => null,
      };
    } catch (_) {
      return null;
    }
  }

  @override
  ChannelInfo channelInfo() {
    // Synchronous accessor required by the interface; the Android channel
    // implementation overrides this with cached native state.
    return const ChannelInfo(
      transport: 'android',
      ready: true,
      detail: 'Android SmsManager',
    );
  }
}

/// Desktop: stub that always reports success, exactly like the Python build.
/// Replace for the Quectel EC200U / AT-command modem backend later.
class DesktopSmsSender implements SmsSender {
  @override
  Future<bool> send(String phone, String message) async {
    // TODO: implement Quectel EC200U / AT-command transport
    return true;
  }

  @override
  Future<SendResult> sendTracked(
      String phone, String message, String trackingId) async {
    // TODO: implement Quectel EC200U / AT-command transport (tracked)
    return const SendResult.dispatched();
  }

  @override
  Future<DeliveryOutcome?> pollDelivery(String trackingId) async => null;

  @override
  ChannelInfo channelInfo() => const ChannelInfo(
        transport: 'desktop',
        ready: true,
        detail: 'Desktop stub (no modem attached)',
      );
}

/// Picks the right sender by platform. The Android MethodChannel closures are
/// injected from `createPlatformSmsSender` in the app layer, so this file
/// never needs `package:flutter/services.dart`.
SmsSender createSmsSender({
  required Future<bool> Function(String phone, String message) androidSend,
  Future<Map<String, dynamic>> Function(
          String phone, String message, String trackingId)?
      androidSendTracked,
  Future<String?> Function(String trackingId)? androidPollDelivery,
  Future<Map<String, dynamic>> Function()? androidChannelInfo,
}) {
  if (Platform.isAndroid) {
    return AndroidSmsSender(
      androidSend,
      sendTrackedViaChannel: androidSendTracked,
      pollDeliveryViaChannel: androidPollDelivery,
      channelInfoViaChannel: androidChannelInfo,
    );
  }
  return DesktopSmsSender();
}

/// Async channel-info lookup: Android queries native state, desktop
/// returns the synchronous [ChannelInfo]. Used by `GET /sms/channel`.
Future<ChannelInfo> resolveChannelInfo(SmsSender sender) async {
  if (sender is AndroidSmsSender) {
    final channel = sender.channelInfoViaChannel;
    if (channel != null) {
      try {
        final data = await channel();
        return ChannelInfo(
          transport: data['transport'] as String? ?? 'android',
          ready: data['ready'] == true,
          detail: data['detail'] as String?,
          extra: {
            if (data['model'] != null) 'model': data['model'],
            if (data['hasTelephony'] != null)
              'hasTelephony': data['hasTelephony'] == true,
            if (data['sendSmsGranted'] != null)
              'sendSmsGranted': data['sendSmsGranted'] == true,
            if (data['readSmsGranted'] != null)
              'readSmsGranted': data['readSmsGranted'] == true,
            if (data['simState'] != null) 'simState': data['simState'],
            if (data['operator'] != null) 'operator': data['operator'],
            if (data['phoneType'] != null) 'phoneType': data['phoneType'],
            if (data['subscriptionId'] != null)
              'subscriptionId': data['subscriptionId'],
          },
        );
      } catch (_) {
        // fall through to the synchronous info
      }
    }
  }
  return sender.channelInfo();
}
