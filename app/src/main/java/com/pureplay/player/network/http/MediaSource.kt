package com.pureplay.player.network.http

import java.io.InputStream

/** A single authorised file that may be served. Streams the original bytes; never decodes. */
interface MediaSource {
    val mimeType: String
    val sizeBytes: Long
    /** Opens a stream positioned at [offset]. Implementations must seek, not read-and-discard where possible. */
    fun openAt(offset: Long): InputStream
}

/** Parsed single byte range, inclusive. */
data class ByteRange(val start: Long, val endInclusive: Long) {
    val length: Long get() = endInclusive - start + 1
}

sealed interface RangeResult {
    data object None : RangeResult
    data class Satisfiable(val range: ByteRange) : RangeResult
    data object Unsatisfiable : RangeResult
}

object RangeParser {
    /**
     * Parses a Range header against [size] (RFC 9110 §14). Multiple ranges are not supported and are
     * served as a full 200 response (allowed by the RFC). Malformed or unsatisfiable single ranges -> 416.
     */
    fun parse(header: String?, size: Long): RangeResult {
        if (header == null) return RangeResult.None
        val h = header.trim()
        if (!h.startsWith("bytes=", ignoreCase = true)) return RangeResult.Unsatisfiable
        val spec = h.substring(6).trim()
        if (spec.contains(',')) return RangeResult.None
        val dash = spec.indexOf('-')
        if (dash < 0) return RangeResult.Unsatisfiable
        val first = spec.substring(0, dash).trim()
        val last = spec.substring(dash + 1).trim()
        if (first.any { !it.isDigit() } || last.any { !it.isDigit() }) return RangeResult.Unsatisfiable
        if (size <= 0) return RangeResult.Unsatisfiable
        return when {
            first.isEmpty() && last.isEmpty() -> RangeResult.Unsatisfiable
            first.isEmpty() -> {
                val suffix = last.toLongOrNull() ?: return RangeResult.Unsatisfiable
                if (suffix == 0L) RangeResult.Unsatisfiable
                else RangeResult.Satisfiable(ByteRange(maxOf(0, size - suffix), size - 1))
            }
            else -> {
                val start = first.toLongOrNull() ?: return RangeResult.Unsatisfiable
                val end = if (last.isEmpty()) size - 1 else (last.toLongOrNull() ?: Long.MAX_VALUE).coerceAtMost(size - 1)
                if (start >= size || end < start) RangeResult.Unsatisfiable
                else RangeResult.Satisfiable(ByteRange(start, end))
            }
        }
    }
}
