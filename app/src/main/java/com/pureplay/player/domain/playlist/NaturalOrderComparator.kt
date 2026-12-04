package com.pureplay.player.domain.playlist

/**
 * Natural alphanumeric ordering: "2 Song" < "10 Song", case-insensitive, with a stable
 * tie-breaker so the order is total and deterministic.
 */
object NaturalOrderComparator : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        var zeroTie = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                val startA = i
                val startB = j
                while (i < a.length && a[i].isDigit()) i++
                while (j < b.length && b[j].isDigit()) j++
                val numA = a.substring(startA, i).trimStart('0')
                val numB = b.substring(startB, j).trimStart('0')
                if (numA.length != numB.length) return numA.length - numB.length
                val cmp = numA.compareTo(numB)
                if (cmp != 0) return cmp
                // Equal value: remember "fewer leading zeros first" only as a final tie-breaker.
                if (zeroTie == 0) zeroTie = (i - startA) - (j - startB)
            } else {
                val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (cmp != 0) return cmp
                i++
                j++
            }
        }
        val remaining = (a.length - i) - (b.length - j)
        if (remaining != 0) return remaining
        if (zeroTie != 0) return zeroTie
        return a.compareTo(b)
    }
}
