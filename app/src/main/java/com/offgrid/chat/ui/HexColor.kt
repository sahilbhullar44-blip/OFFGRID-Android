package com.offgrid.chat.ui

/** "#1E90FF" or "1e90ff" as a number; null until all six characters are there. */
fun parseHex(text: String): Int? {
    val digits = text.trim().removePrefix("#")
    if (digits.length != 6 || digits.any { it.digitToIntOrNull(16) == null }) return null
    return digits.toInt(16)
}
