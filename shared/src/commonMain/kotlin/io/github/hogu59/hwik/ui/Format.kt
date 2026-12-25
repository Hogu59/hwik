package io.github.hogu59.hwik.ui

import kotlin.math.roundToLong

private val UNITS = listOf("KB", "MB", "GB", "TB")

/** Finder와 Android처럼 1000바이트를 1KB로 센다. */
internal fun formatBytes(bytes: Long): String {
    if (bytes < 1000) return "$bytes B"
    var value = bytes / 1000.0
    var unit = 0
    while (value >= 999.95 && unit < UNITS.lastIndex) {
        value /= 1000
        unit++
    }
    val tenths = (value * 10).roundToLong()
    return "${tenths / 10}.${tenths % 10} ${UNITS[unit]}"
}
