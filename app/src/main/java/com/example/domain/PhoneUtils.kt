package com.example.domain

private val NON_PHONE_CHARS = Regex("[^\\d+]")
private val E164_PATTERN = Regex("^\\+[1-9]\\d{1,14}$")

/**
 * Strips everything except digits and '+' and requires valid E.164 format.
 */
fun cleanAndValidatePhone(phoneNumber: String?): String? {
    if (phoneNumber == null) return null
    val cleaned = phoneNumber.replace(NON_PHONE_CHARS, "")
    return if (E164_PATTERN.matches(cleaned)) cleaned else null
}
