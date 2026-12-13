/// One webhook subscription (fixed `sms.*` event namespace):
/// `sms.dispatched`, `sms.delivered`, `sms.undelivered`, `sms.failed`,
/// `sms.cancelled`, `sms.scheduled`, `sms.queued`, `sms.sending`.
/// An empty [events] list subscribes to all events.
class WebhookSubscription {
  final String id;
  final String url;
  final List<String> events;
  final String? secret;
  final bool active;
  final DateTime createdAt;

  const WebhookSubscription({
    required this.id,
    required this.url,
    this.events = const [],
    this.secret,
    this.active = true,
    required this.createdAt,
  });

  bool wants(String event) =>
      active && (events.isEmpty || events.contains(event));

  Map<String, dynamic> toJson() => {
        'id': id,
        'url': url,
        'events': events,
        'secret': secret,
        'active': active,
        'createdAt': createdAt.toUtc().toIso8601String(),
      };

  factory WebhookSubscription.fromJson(Map<String, dynamic> json) =>
      WebhookSubscription(
        id: json['id'] as String,
        url: json['url'] as String,
        events: (json['events'] as List<dynamic>?)
                ?.map((e) => e.toString())
                .toList() ??
            const [],
        secret: json['secret'] as String?,
        active: json['active'] as bool? ?? true,
        createdAt: DateTime.parse(json['createdAt'] as String),
      );
}
