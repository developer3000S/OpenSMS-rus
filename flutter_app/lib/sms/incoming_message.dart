/// One incoming SMS read from the Android SMS provider or received via
/// broadcast. Stored as JSON lines in `<data>/sms/inbox.json`.
class IncomingMessage {
  final String id;
  final String sender;
  final String body;
  final DateTime receivedAt;

  const IncomingMessage({
    required this.id,
    required this.sender,
    required this.body,
    required this.receivedAt,
  });

  Map<String, dynamic> toJson() => {
        'id': id,
        'sender': sender,
        'body': body,
        'receivedAt': receivedAt.toUtc().toIso8601String(),
      };

  factory IncomingMessage.fromJson(Map<String, dynamic> json) =>
      IncomingMessage(
        id: json['id'] as String,
        sender: json['sender'] as String,
        body: json['body'] as String,
        receivedAt: DateTime.parse(json['receivedAt'] as String),
      );
}
