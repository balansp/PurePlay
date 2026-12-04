package com.pureplay.player.domain.safety

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Denon master volume ("MV") absolute scale, per the Denon AVR control protocol:
 * 0.0 .. 98.0 in 0.5 steps, 80.0 == 0 dB. Two digits for whole values ("MV45"),
 * three digits for half steps ("MV455" == 45.5).
 */
object DenonVolumeScale {
    const val MIN = 0.0
    const val MAX = 98.0
    const val ZERO_DB = 80.0
    const val STEP = 0.5

    fun toDecibels(absolute: Double): Double = absolute - ZERO_DB
    fun fromDecibels(db: Double): Double = db + ZERO_DB

    fun isValid(absolute: Double): Boolean =
        absolute in MIN..MAX && abs(absolute * 2 - (absolute * 2).roundToLong()) < 1e-9

    /** Snaps down to the nearest 0.5 step so rounding can never raise the volume. */
    fun snapDown(absolute: Double): Double = floor(absolute * 2 + 1e-9) / 2

    /** Encodes for the wire: 45.0 -> "45", 45.5 -> "455", 5.5 -> "055". */
    fun encode(absolute: Double): String {
        require(isValid(absolute)) { "Invalid Denon volume $absolute" }
        val whole = floor(absolute).toInt()
        val half = absolute - whole >= 0.5
        return whole.toString().padStart(2, '0') + if (half) "5" else ""
    }

    /** Decodes a parameter such as "45", "455", "MAX 80" value part. Returns null if malformed. */
    fun decode(value: String): Double? {
        val v = value.trim()
        if (v.isEmpty() || !v.all { it.isDigit() }) return null
        val result = when (v.length) {
            2 -> v.toInt().toDouble()
            3 -> if (v[2] == '5') v.substring(0, 2).toInt() + 0.5 else if (v[2] == '0') v.substring(0, 2).toInt().toDouble() else return null
            else -> return null
        }
        return result.takeIf { isValid(it) }
    }
}
