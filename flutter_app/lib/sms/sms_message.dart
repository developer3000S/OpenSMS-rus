import 'sms_event.dart';

/// Persisted SMS message resource (Phase 1 API).
/// Stored as JSON lines in `<data>/sms/messages.json` (one object per line).
class SmsMessage {
  static const statusScheduled = 'scheduled';
  static const statusQueued = 'queued';
  static const statusSending = 'sending';
  static const statusDispatched = 'dispatched';
  static const statusDelivered = 'delivered';
  static const statusFailed = 'failed';
  static const statusUndelivered = 'undelivered';
  static const statusCancelled = 'cancelled';

  static const allStatuses = [
    statusScheduled,
    statusQueued,
    statusSending,
    statusDispatched,
    statusDelivered,
    statusFailed,
    statusUndelivered,
    statusCancelled,
  ];

  final String id;
  final String? clientRequestId;
  final String number;
  final String text;
  String status;
  final int segments;
  final String encoding;
  final DateTime createdAt;
  DateTime updatedAt;
  final DateTime? sendAt;
  final String? retryOf;
  String? error;

  /// Status history, oldest first. Persisted inside the message JSON so
  /// `GET /sms/messages/{id}/events` works across restarts.
  final List<SmsEvent> events;

  SmsMessage({
    required this.id,
    this.clientRequestId,
    required this.number,
    required this.text,
    required this.status,
    required this.segments,
    required this.encoding,
    required this.createdAt,
    DateTime? updatedAt,
    this.sendAt,
    this.retryOf,
    this.error,
    List<SmsEvent>? events,
  })  : updatedAt = updatedAt ?? DateTime.now().toUtc(),
        events = events ??
            [SmsEvent(status, createdAt.toUtc())];

  Map<String, dynamic> toJson() => {
        'id': id,
        'clientRequestId': clientRequestId,
        'number': number,
        'text': text,
        'status': status,
        'segments': segments,
        'encoding': encoding,
        'createdAt': createdAt.toUtc().toIso8601String(),
        'updatedAt': updatedAt.toUtc().toIso8601String(),
        'sendAt': sendAt?.toUtc().toIso8601String(),
        'retryOf': retryOf,
        'error': error,
        'events': events.map((e) => e.toJson()).toList(),
      };

  factory SmsMessage.fromJson(Map<String, dynamic> json) {
    return SmsMessage(
      id: json['id'] as String,
      clientRequestId: json['clientRequestId'] as String?,
      number: json['number'] as String,
      text: json['text'] as String,
      status: json['status'] as String,
      segments: (json['segments'] as num?)?.toInt() ?? 0,
      encoding: json['encoding'] as String? ?? 'GSM-7',
      createdAt: DateTime.parse(json['createdAt'] as String),
      updatedAt: DateTime.parse(json['updatedAt'] as String),
      sendAt: json['sendAt'] != null
          ? DateTime.parse(json['sendAt'] as String)
          : null,
      retryOf: json['retryOf'] as String?,
      error: json['error'] as String?,
      events: _parseEvents(json),
    );
  }

  static List<SmsEvent> _parseEvents(Map<String, dynamic> json) {
    final raw = json['events'];
    if (raw is List) {
      final parsed = <SmsEvent>[];
      for (final entry in raw) {
        if (entry is Map<String, dynamic>) {
          try {
            parsed.add(SmsEvent.fromJson(entry));
          } catch (_) {
            // Skip a single malformed event, keep the rest.
          }
        }
      }
      if (parsed.isNotEmpty) return parsed;
    }
    // Messages persisted before the events API existed: synthesize the
    // creation event from the stored fields.
    return [
      SmsEvent(
        json['status'] as String,
        DateTime.parse(json['createdAt'] as String),
      ),
    ];
  }

  void touch() => updatedAt = DateTime.now().toUtc();

  /// Moves the message to [newStatus], recording the transition in
  /// [events]. Returns false (no-op) when the status is unchanged.
  bool transitionTo(String newStatus, {String? detail}) {
    if (status == newStatus) return false;
    status = newStatus;
    events.add(SmsEvent(newStatus, DateTime.now().toUtc(), detail: detail));
    touch();
    return true;
  }

  /// Appends an event without a status change (e.g. webhook delivery).
  void record(String eventStatus, {String? detail}) {
    events.add(SmsEvent(eventStatus, DateTime.now().toUtc(), detail: detail));
  }
}
