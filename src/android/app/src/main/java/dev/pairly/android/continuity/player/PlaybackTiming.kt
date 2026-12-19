package dev.pairly.android.continuity.player

import kotlin.math.round

internal data class SoundPoint(val second: Int, val lag: Int)

internal fun soundCorrection(points: List<SoundPoint>, second: Double, trim: Int, original: Boolean): Int {
    val lag = if (original || points.isEmpty()) 0 else {
        val i = points.indexOfFirst { it.second >= second }
        when {
            i < 0 -> points.last().lag
            i == 0 -> points.first().lag
            else -> {
                val a = points[i - 1]
                val b = points[i]
                val fraction = (second - a.second) / (b.second - a.second).coerceAtLeast(1)
                round((a.lag + fraction * (b.lag - a.lag)) / 20).toInt() * 20
            }
        }
    }
    return trim.coerceIn(-2000, 2000) - lag
}
