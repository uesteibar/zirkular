package com.uesteibar.zirkular.replica

/*
 * Fractional ranks, the client side of `src/rank.rs`, as the web has them (web/src/replica/rank.ts):
 * a rank is a base-62 fraction written with digits in ASCII order, so ranks sort by plain string
 * comparison and there is always room between two of them. The client uses this only to show a drop
 * at once; the log's `issue.ranked` replaces it.
 */

private const val DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
private const val BASE = DIGITS.length
private const val ZERO = '0'

private fun valueOf(digit: Char): Int = maxOf(0, DIGITS.indexOf(digit))

/**
 * A rank strictly between `lower` and `upper`; `null` means no bound on that side.
 * Throws [IllegalArgumentException] when `lower` does not sort before `upper`.
 */
fun between(lower: String?, upper: String?): String {
    require(lower == null || upper == null || lower < upper) { "the lower rank must sort before the upper one" }
    return midpoint(lower.orEmpty(), upper)
}

private fun midpoint(lower: String, upper: String?): String {
    if (upper != null) {
        var shared = 0
        while (shared < upper.length && (lower.getOrNull(shared) ?: ZERO) == upper[shared]) shared++
        if (shared > 0) return upper.take(shared) + midpoint(lower.drop(shared), upper.drop(shared))
    }
    val low = if (lower.isEmpty()) 0 else valueOf(lower[0])
    val high = if (upper.isNullOrEmpty()) BASE else valueOf(upper[0])
    // The digit halfway, rounded up.
    if (high - low > 1) return DIGITS[(low + high + 1) / 2].toString()
    // The digits are adjacent and `upper` goes on: its first digit alone sits between.
    if (upper != null && upper.length > 1) return upper[0].toString()
    return DIGITS[low] + midpoint(lower.drop(1), null)
}

/** The neighbors of a drop: the issue it lands directly above (`before`) and the one directly below it (`after`). */
data class Placement(val before: String? = null, val after: String? = null)

/** The slots of a column a move may land in, counted from the top: from `lower` to `upper`. */
data class SlotRange(val lower: Int, val upper: Int)

/**
 * Where a move lands in a column (its issues without the moving one, top to
 * bottom), read the way the server reads `before` and `after`: `before` is the
 * neighbor it lands directly above, `after` the one directly below it.
 * `null` when a neighbor is not in the column.
 */
fun slotRange(column: List<Issue>, at: Placement): SlotRange? {
    fun position(key: String) = column.indexOfFirst { it.key == key }
    val above = if (at.after == null) -1 else position(at.after)
    val below = if (at.before == null) column.size else position(at.before)
    if ((at.after != null && above < 0) || (at.before != null && below < 0)) return null
    if (at.before != null && at.after != null) return if (above < below) SlotRange(lower = above + 1, upper = below) else null
    if (at.before != null) return SlotRange(lower = below, upper = below)
    if (at.after != null) return SlotRange(lower = above + 1, upper = above + 1)
    return SlotRange(lower = 0, upper = 0)
}

/**
 * The rank an issue needs to land at `at` in `column`, or `null` when it
 * already sits there (`own` is its rank when it is in this column already).
 */
fun rankFor(column: List<Issue>, at: Placement, own: String?): String? {
    val range = slotRange(column, at) ?: return null
    val lowerRank = if (range.lower > 0) column[range.lower - 1].rank else null
    val upperRank = if (range.upper < column.size) column[range.upper].rank else null
    if (own != null && (lowerRank == null || lowerRank < own) && (upperRank == null || own < upperRank)) return null
    return between(lowerRank, upperRank)
}
