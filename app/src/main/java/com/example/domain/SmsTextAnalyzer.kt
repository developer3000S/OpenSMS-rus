package com.example.domain

data class SmsTextInfo(
    val encoding: String,
    val characters: Int,
    val segments: Int
)

private const val GSM_BASIC =
    "@£\$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?¡" +
        "ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿" +
        "abcdefghijklmnopqrstuvwxyzäöñüà"

private const val GSM_EXTENSION = "^{}\\[]~|€"

/**
 * Analyzes SMS text encoding (GSM-7 vs UCS-2) and calculates segment count
 * following standard 3GPP GSM 03.38 packing limits.
 */
fun analyzeSmsText(text: String): SmsTextInfo {
    var totalUnits = 0
    var isGsm = true
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val charCount = Character.charCount(cp)
        if (charCount > 1) {
            isGsm = false
            break
        }
        val ch = text[i]
        when {
            GSM_BASIC.indexOf(ch) >= 0 -> totalUnits += 1
            GSM_EXTENSION.indexOf(ch) >= 0 -> totalUnits += 2
            else -> {
                isGsm = false
                break
            }
        }
        i += charCount
    }

    if (!isGsm) {
        val chars = text.length
        val segments = when {
            chars == 0 -> 0
            chars <= 70 -> 1
            else -> (chars + 66) / 67
        }
        return SmsTextInfo(encoding = "UCS-2", characters = chars, segments = segments)
    }

    val segments = when {
        totalUnits == 0 -> 0
        totalUnits <= 160 -> 1
        else -> (totalUnits + 152) / 153
    }
    return SmsTextInfo(encoding = "GSM-7", characters = totalUnits, segments = segments)
}
