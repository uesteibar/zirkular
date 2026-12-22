package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.ui.inbox.DiffOp
import com.uesteibar.zirkular.ui.inbox.DiffPiece
import com.uesteibar.zirkular.ui.inbox.wordDiff
import com.uesteibar.zirkular.ui.inbox.wordDiffCells

/** A changed place with the lines around it, or [Gap] for unchanged lines that are left out. */
sealed interface DiffRow {
    data object Gap : DiffRow
    data class Hunk(val pieces: List<DiffPiece>) : DiffRow
}

// The web has the same rules and numbers (views/issue/editDiff.ts); android/parity/description-diff.json holds both to them.

/** The most cells the line table may have. Over it, everything between the shared start and end is one changed run. */
private const val MAX_LINE_CELLS = 4_000_000L

/** The most cells the word tables of one edit may have together. A run that does not fit shows whole lines. */
private const val MAX_WORD_CELLS = 2_000_000L

/**
 * A rewritten run keeps only stray words, and showing them where they fell chops both texts up.
 * From this many characters (spaces aside) on the shorter side, a run that keeps less than this
 * share of them shows whole lines instead.
 */
private const val REWRITE_MIN_CHARS = 40
private const val REWRITE_KEPT_SHARE = 0.3

private fun solid(text: String): Int = text.count { !it.isWhitespace() }

private fun isRewrite(pieces: List<DiffPiece>, del: String, add: String): Boolean {
    val short = minOf(solid(del), solid(add))
    val kept = pieces.sumOf { if (it.op == DiffOp.Same) solid(it.text) else 0 }
    return short >= REWRITE_MIN_CHARS && kept < short * REWRITE_KEPT_SHARE
}

/** The lines of a text. An empty text has none; line endings and empty lines at the end do not count. */
private fun lines(text: String): List<String> {
    val t = text.replace("\r\n", "\n").trimEnd('\n')
    return if (t.isEmpty()) emptyList() else t.split('\n')
}

/** A line both texts have, or a run of lines where they differ. */
private sealed interface Segment {
    data class Same(val text: String) : Segment
    class Changed(val del: MutableList<String> = mutableListOf(), val add: MutableList<String> = mutableListOf()) : Segment
}

/** The two texts lined up by lines, from the longest common subsequence. */
private fun segments(a: List<String>, b: List<String>): List<Segment> {
    var head = 0
    while (head < a.size && head < b.size && a[head] == b[head]) head++
    var tail = 0
    while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) tail++
    val x = a.subList(head, a.size - tail)
    val y = b.subList(head, b.size - tail)

    val out = mutableListOf<Segment>()
    a.subList(0, head).forEach { out += Segment.Same(it) }
    fun changed() = out.lastOrNull() as? Segment.Changed ?: Segment.Changed().also { out += it }
    var i = 0
    var j = 0
    if (x.size.toLong() * y.size <= MAX_LINE_CELLS) {
        // lcs[p][q]: how many lines x[p..] and y[q..] have in common, in order.
        val lcs = Array(x.size + 1) { IntArray(y.size + 1) }
        for (p in x.size - 1 downTo 0) {
            for (q in y.size - 1 downTo 0) {
                lcs[p][q] = if (x[p] == y[q]) lcs[p + 1][q + 1] + 1 else maxOf(lcs[p + 1][q], lcs[p][q + 1])
            }
        }
        while (i < x.size && j < y.size) {
            if (x[i] == y[j]) {
                out += Segment.Same(x[i])
                i++
                j++
            } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
                changed().del += x[i++]
            } else {
                changed().add += y[j++]
            }
        }
    }
    while (i < x.size) changed().del += x[i++]
    while (j < y.size) changed().add += y[j++]
    a.subList(a.size - tail, a.size).forEach { out += Segment.Same(it) }
    return out
}

/** Which segments show: every change, and the unchanged lines around it out to the nearest one that is not blank. */
private fun shown(all: List<Segment>): BooleanArray {
    val out = BooleanArray(all.size) { all[it] is Segment.Changed }
    all.forEachIndexed { at, segment ->
        if (segment !is Segment.Changed) return@forEachIndexed
        for (step in intArrayOf(-1, 1)) {
            var k = at + step
            while (k in all.indices) {
                val near = all[k] as? Segment.Same ?: break
                out[k] = true
                if (near.text.isNotBlank()) break
                k += step
            }
        }
    }
    return out
}

/** Pieces of one kind that follow each other are one. */
private class Pieces {
    private val ops = mutableListOf<DiffOp>()
    private val texts = mutableListOf<StringBuilder>()

    fun add(op: DiffOp, text: String) {
        if (text.isEmpty()) return
        if (ops.lastOrNull() == op) {
            texts.last().append(text)
        } else {
            ops += op
            texts += StringBuilder(text)
        }
    }

    fun list(): List<DiffPiece> = ops.indices.map { DiffPiece(ops[it], texts[it].toString()) }
}

/**
 * What an edit of a description changed, over its Markdown source: diffed by lines, then by words inside each
 * changed run. No rows when nothing changed.
 */
fun editDiff(before: String, after: String): List<DiffRow> {
    val all = segments(lines(before), lines(after))
    if (all.none { it is Segment.Changed }) return emptyList()
    val show = shown(all)
    val rows = mutableListOf<DiffRow>()
    var hunk: Pieces? = null
    var cells = MAX_WORD_CELLS
    fun close() {
        hunk?.let { rows += DiffRow.Hunk(it.list()) }
        hunk = null
    }
    all.forEachIndexed { at, segment ->
        if (!show[at]) {
            close()
            if (rows.lastOrNull() != DiffRow.Gap) rows += DiffRow.Gap
            return@forEachIndexed
        }
        val open = hunk?.also { it.add(DiffOp.Same, "\n") } ?: Pieces().also { hunk = it }
        when (segment) {
            is Segment.Same -> open.add(DiffOp.Same, segment.text)
            is Segment.Changed -> {
                val del = segment.del.joinToString("\n")
                val add = segment.add.joinToString("\n")
                val both = segment.del.isNotEmpty() && segment.add.isNotEmpty()
                val cost = if (both) wordDiffCells(del, add) else 0L
                val affordable = cost in 1..cells
                if (affordable) cells -= cost
                val pieces = if (affordable) wordDiff(del, add) else null
                if (pieces != null && !isRewrite(pieces, del, add)) {
                    pieces.forEach { open.add(it.op, it.text) }
                } else {
                    if (segment.del.isNotEmpty()) open.add(DiffOp.Del, del)
                    if (both) open.add(DiffOp.Same, "\n")
                    if (segment.add.isNotEmpty()) open.add(DiffOp.Add, add)
                }
            }
        }
    }
    close()
    return rows
}
