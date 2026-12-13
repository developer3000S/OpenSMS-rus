/// One entry in a message's status history (GET /sms/messages/{id}/events).
class SmsEvent {
  final String status;
  final DateTime at;
  final String? detail;

  const SmsEvent(this.status, this.at, {this.detail});

  Map<String, dynamic> toJson() => {
        'status': status,
        'at': at.toUtc().toIso8601String(),
        'detail': detail,
      };

  factory SmsEvent.fromJson(Map<String, dynamic> json) => SmsEvent(
        json['status'] as String,
        DateTime.parse(json['at'] as String),
        detail: json['detail'] as String?,
      );
}
