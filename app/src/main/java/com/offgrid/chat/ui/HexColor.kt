package com.offgrid.chat.ui

/** "#1E90FF" or "1e90ff" as a number; null until all six characters are there. */
fun parseHex(text: String): Int? {
    val digits = text.trim().removePrefix("#")
    if (digits.length != 6 || digits.any { it.digitToIntOrNull(16) == null }) return null
    return digits.toInt(16)
}

/**
 * Where a touch lands on the colour wheel, measured from its centre: the angle is the hue (0 to 360,
 * clockwise from the right) and the distance is how strong the colour is (0 in the middle, 1 at the rim).
 */
fun wheelPick(dx: Float, dy: Float, radius: Float): Pair<Float, Float> {
    val angle = Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble())).toFloat()
    val hue = (angle + 360f) % 360f
    val strength = (kotlin.math.hypot(dx, dy) / radius).coerceIn(0f, 1f)
    return hue to strength
}
