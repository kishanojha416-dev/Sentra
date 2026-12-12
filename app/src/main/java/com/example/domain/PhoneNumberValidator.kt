package com.example.domain

/**
 * Normalizes and validates Indian mobile phone numbers (+91XXXXXXXXXX).
 * Also masks phone numbers so private numbers are never exposed in diagnostic logs.
 */
object PhoneNumberValidator {

    private val INDIAN_MOBILE_REGEX = Regex("^\\+91[6-9]\\d{9}$")

    fun normalizeIndianPhone(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val digitsOnly = trimmed.filter { it.isDigit() }
        val normalized = when {
            digitsOnly.length == 10 && digitsOnly[0] in '6'..'9' -> "+91$digitsOnly"
            digitsOnly.length == 11 && digitsOnly.startsWith("0") && digitsOnly[1] in '6'..'9' ->
                "+91${digitsOnly.substring(1)}"
            digitsOnly.length == 12 && digitsOnly.startsWith("91") && digitsOnly[2] in '6'..'9' ->
                "+$digitsOnly"
            else -> return null
        }
        return if (INDIAN_MOBILE_REGEX.matches(normalized)) normalized else null
    }

    fun isValidIndianPhone(raw: String): Boolean = normalizeIndianPhone(raw) != null

    /**
     * Masks phone number for safe display in logs: +919876543210 -> +91 ******3210
     */
    fun maskForLog(phone: String): String {
        val clean = phone.trim()
        if (clean.length < 4) return "****"
        val lastFour = clean.takeLast(4)
        return if (clean.startsWith("+91")) "+91 ******$lastFour" else "******$lastFour"
    }
}
