import 'dart:async';
import '../sms/sms_message.dart';
import '../sms/sms_sender.dart';
import '../storage/message_store.dart';

typedef DispatchLog = void Function(String message);

/// Fired when a message reaches a (new) status, after persistence.
/// Used by the server to fan out webhook notifications.
/// [detail] carries the error text for failure transitions.
typedef MessageTransitionListener = Future<void> Function(
    SmsMessage message, String? detail);

/// Owns the send queue: promotes due `scheduled` messages to `queued`,
/// sends them through [SmsSender], and then follows delivery reports:
///
///   queued -> sending -> dispatched -> delivered | undelivered
///                                 \---> failed (send error/timeout)
///   queued -> sending -> failed
///
/// Delivery reports come from two sources:
/// - polling [SmsSender.pollDelivery] (pull), and
/// - [applyDeliveryReport] (push from Android PendingIntent broadcasts,
///   wired through the `opensms/sms-events` MethodChannel).
/// Both are funneled through [_applyOutcome] with a dedupe guard so a
/// late/duplicate report cannot overwrite a terminal status.
class MessageDispatcher {
  final MessageStore _store;
  final SmsSender _sender;
  final DispatchLog _log;
  final MessageTransitionListener? _onTransition;

  Timer? _timer;
  bool _processing = false;
  bool _closed = false;

  /// trackingId (= message id) -> time the send was accepted.
  final Map<String, DateTime> _pendingDelivery = {};

  /// How long to wait for a delivery report before giving up and leaving
  /// the message in `dispatched`. Reports arriving later are ignored.
  static const deliveryTimeout = Duration(minutes: 10);

  MessageDispatcher(this._store, this._sender, this._log,
      {MessageTransitionListener? onTransition})
      : _onTransition = onTransition;

  /// The fan-out callback (webhooks), exposed so the server can notify
  /// subscribers about transitions it performs itself (cancel).
  MessageTransitionCallback? get transitionListener {
    final listener = _onTransition;
    if (listener == null) return null;
    return (message) => listener(message, message.error);
  }

  Future<void> start() async {
    // Recover any messages left in `sending` by a previous run.
    for (final m in _store.all) {
      if (m.status == SmsMessage.statusSending) {
        await _transition(m, SmsMessage.statusFailed,
            error: 'Send interrupted by app restart');
        _log('Recovered interrupted message ${m.id} -> failed');
      }
    }
    _timer = Timer.periodic(const Duration(seconds: 1), (_) => _tick());
    unawaited(_tick());
  }

  Future<void> stop() async {
    _closed = true;
    _timer?.cancel();
    _timer = null;
  }

  /// Applies a status transition: persists, records the event and fires
  /// the webhook listener. Never throws.
  Future<void> _transition(SmsMessage message, String newStatus,
      {String? error, String? detail}) async {
    await _store.transition(
      message,
      newStatus,
      error: error,
      detail: detail ?? error,
      onTransition: _onTransition == null
          ? null
          : (m) => _onTransition(m, m.error),
    );
  }

  Future<void> _tick() async {
    if (_closed || _processing) return;
    _processing = true;
    try {
      await _promoteDue();
      await _pollDeliveries();
      await _processNext();
    } catch (e) {
      _log('Dispatcher error: $e');
    } finally {
      _processing = false;
    }
  }

  Future<void> _promoteDue() async {
    final now = DateTime.now().toUtc();
    for (final m in _store.all) {
      if (m.status == SmsMessage.statusScheduled &&
          m.sendAt != null &&
          !m.sendAt!.toUtc().isAfter(now)) {
        await _transition(m, SmsMessage.statusQueued);
      }
    }
  }

  Future<void> _processNext() async {
    SmsMessage? next;
    for (final m in _store.all) {
      if (m.status == SmsMessage.statusQueued) {
        next = m;
        break;
      }
    }
    if (next == null) return;

    await _transition(next, SmsMessage.statusSending);

    SendResult result;
    try {
      result = await _sender.sendTracked(next.number, next.text, next.id);
    } catch (e) {
      result = SendResult.failed(e.toString());
    }

    if (result.accepted) {
      await _transition(next, SmsMessage.statusDispatched);
      _log('SMS dispatched to: ${next.number}');
      if (result.trackable) {
        _pendingDelivery[next.id] = DateTime.now().toUtc();
      }
    } else {
      await _transition(next, SmsMessage.statusFailed,
          error: result.error ?? 'SMS failed to send');
      _log('SMS failed to: ${next.number}');
    }
  }

  Future<void> _pollDeliveries() async {
    if (_pendingDelivery.isEmpty) return;
    final now = DateTime.now().toUtc();
    for (final entry in _pendingDelivery.entries.toList()) {
      final message = _store.byId(entry.key);
      if (message == null) {
        _pendingDelivery.remove(entry.key);
        continue;
      }
      // Terminal already (e.g. resolved via push): stop polling.
      if (message.status != SmsMessage.statusDispatched) {
        _pendingDelivery.remove(entry.key);
        continue;
      }
      if (now.difference(entry.value) > deliveryTimeout) {
        // No report within the window: keep `dispatched` (Phase-1
        // semantics) but stop polling and record what happened.
        message.record('delivery_timeout',
            detail: 'No delivery report within '
                '${deliveryTimeout.inMinutes} minutes');
        await _store.update(message);
        if (_onTransition != null) {
          try {
            await _onTransition(message, message.error);
          } catch (_) {}
        }
        _pendingDelivery.remove(entry.key);
        _log('Delivery report timed out for ${message.id}');
        continue;
      }
      DeliveryOutcome? outcome;
      try {
        outcome = await _sender.pollDelivery(entry.key);
      } catch (_) {
        outcome = null;
      }
      if (outcome != null) {
        await applyDeliveryReport(entry.key, outcome);
      }
    }
  }

  /// Push entry point for delivery reports (Android sent/delivered
  /// broadcasts via the `opensms/sms-events` channel). Idempotent:
  /// late or duplicate reports are ignored.
  Future<bool> applyDeliveryReport(
      String trackingId, DeliveryOutcome outcome,
      {String? detail}) async {
    final message = _store.byId(trackingId);
    if (message == null) return false;
    // Only a dispatched message can still move.
    if (message.status != SmsMessage.statusDispatched) return false;
    final newStatus = switch (outcome) {
      DeliveryOutcome.delivered => SmsMessage.statusDelivered,
      DeliveryOutcome.undelivered => SmsMessage.statusUndelivered,
      DeliveryOutcome.failed => SmsMessage.statusFailed,
    };
    final errorText = outcome == DeliveryOutcome.delivered
        ? null
        : (detail ??
            (outcome == DeliveryOutcome.failed
                ? 'Delivery failed'
                : 'Message not delivered'));
    await _transition(message, newStatus, error: errorText, detail: detail);
    _pendingDelivery.remove(trackingId);
    _log('Delivery report for ${message.id}: $newStatus');
    return true;
  }

  /// Wake the loop immediately (e.g. after enqueue/cancel/retry).
  Future<void> kick() => _tick();
}
