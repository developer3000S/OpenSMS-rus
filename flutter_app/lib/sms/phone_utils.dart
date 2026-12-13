/// Phone number cleaning/validation mirroring the Python implementation:
/// strip everything except digits and leading '+', then require E.164
/// (`^\+[1-9]\d{1,14}$`) — 2..16 characters total.
String? cleanAndValidatePhone(Object? phoneNumber) {
  if (phoneNumber is! String) return null;
  final cleaned = phoneNumber.replaceAll(RegExp(r'[^\d+]'), '');
  final pattern = RegExp(r'^\+[1-9]\d{1,14}$');
  if (pattern.hasMatch(cleaned)) return cleaned;
  return null;
}
