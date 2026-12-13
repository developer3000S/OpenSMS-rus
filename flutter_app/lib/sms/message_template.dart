/// Reusable SMS text template with `{{variable}}` placeholders.
/// Stored in `<data>/sms/templates.json` keyed by template id.
class MessageTemplate {
  final String id;
  final String text;

  const MessageTemplate({required this.id, required this.text});

  Map<String, dynamic> toJson() => {'id': id, 'text': text};

  factory MessageTemplate.fromJson(Map<String, dynamic> json) =>
      MessageTemplate(
        id: json['id'] as String,
        text: json['text'] as String? ?? '',
      );

  /// Substitutes `{{name}}` placeholders from [variables].
  /// Returns null when a required variable is missing.
  String? render(Map<String, dynamic> variables) {
    final pattern = RegExp(r'\{\{\s*([A-Za-z0-9_]+)\s*\}\}');
    String? missing;
    final rendered = text.replaceAllMapped(pattern, (match) {
      final name = match.group(1)!;
      final value = variables[name];
      if (value == null) {
        missing = name;
        return match.group(0)!;
      }
      return value.toString();
    });
    return missing == null ? rendered : null;
  }
}
