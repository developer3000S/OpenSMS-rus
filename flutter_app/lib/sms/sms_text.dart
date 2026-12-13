// SMS text analysis: encoding (GSM-7 vs UCS-2) and segment counting.
// Mirrors standard GSM 03.38 / 3GPP packing rules used by carriers.

class SmsTextInfo {
  final String encoding; // 'GSM-7' | 'UCS-2'
  final int characters;
  final int segments;

  const SmsTextInfo(this.encoding, this.characters, this.segments);

  Map<String, dynamic> toJson() => {
        'encoding': encoding,
        'characters': characters,
        'segments': segments,
      };
}

// GSM 03.38 basic character set (excluding the escape to extension table).
const String _gsmBasic =
    '@£\$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !"#¤%&\'()*+,-./0123456789:;<=>?¡'
    'ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿'
    'abcdefghijklmnopqrstuvwxyzäöñüà';

// Extension-table characters cost 2 units (escape + char).
const String _gsmExtension = '^{}\\[]~|€';

/// Analyzes [text] and reports encoding/characters/segments.
/// Segment limits: GSM-7 — 160 (single) / 153 (concatenated);
/// UCS-2 — 70 (single) / 67 (concatenated).
SmsTextInfo analyzeSmsText(String text) {
  final units = <int>[];
  var isGsm = true;
  for (final rune in text.runes) {
    final ch = String.fromCharCode(rune);
    if (_gsmBasic.contains(ch)) {
      units.add(1);
    } else if (_gsmExtension.contains(ch)) {
      units.add(2);
    } else {
      isGsm = false;
      break;
    }
  }

  if (!isGsm) {
    // UCS-2 length in UTF-16 code units.
    final chars = text.length;
    final segments = chars <= 70
        ? (chars == 0 ? 0 : 1)
        : (chars + 66) ~/ 67;
    return SmsTextInfo('UCS-2', chars, segments);
  }

  final total = units.fold<int>(0, (a, b) => a + b);
  final segments =
      total <= 160 ? (total == 0 ? 0 : 1) : (total + 152) ~/ 153;
  return SmsTextInfo('GSM-7', total, segments);
}
