package com.uesteibar.zirkular.ui.inbox

enum class DiffOp { Same, Add, Del }

data class DiffPiece(val op: DiffOp, val text: String)

private val TOKEN_RE = Regex("\\n|[^\\S\\n]+|\\S+")
private val GAP_RE = Regex("^[^\\S\\n]+$")
private val LEAD_SPACE_RE = Regex("^[^\\S\\n]+")
private val TRAIL_SPACE_RE = Regex("[^\\S\\n]+$")

private fun tokens(s: String): List<String> = TOKEN_RE.findAll(s).map { it.value }.toList()

/** The cells of the table [wordDiff] fills for these two texts: what it costs. */
fun wordDiffCells(before: String, after: String): Long = tokens(before).size.toLong() * tokens(after).size

/**
 * Word-level diff for edited drafts, ported from `web/src/views/decision/diff.ts`.
 * Equal text matches as early as possible and a replacement reads removal first.
 */
fun wordDiff(before: String, after: String): List<DiffPiece> {
    val a = tokens(before)
    val b = tokens(after)
    val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.size - 1 downTo 0) {
        for (j in b.size - 1 downTo 0) {
            lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        }
    }
    val raw = mutableListOf<DiffPiece>()
    var i = 0
    var j = 0
    while (i < a.size || j < b.size) {
        if (i < a.size && j < b.size && a[i] == b[j]) {
            raw.push(DiffOp.Same, a[i])
            i++
            j++
        } else if (j >= b.size || (i < a.size && lcs[i + 1][j] >= lcs[i][j + 1])) {
            raw.push(DiffOp.Del, a[i++])
        } else {
            raw.push(DiffOp.Add, b[j++])
        }
    }
    return groupRuns(raw)
}

private fun MutableList<DiffPiece>.push(op: DiffOp, text: String) {
    if (text.isEmpty()) return
    val last = lastOrNull()
    if (last != null && last.op == op) {
        this[lastIndex] = last.copy(text = last.text + text)
    } else {
        add(DiffPiece(op, text))
    }
}

private fun isGap(p: DiffPiece?): Boolean = p != null && p.op == DiffOp.Same && GAP_RE.matches(p.text)
private fun isChange(p: DiffPiece?): Boolean = p != null && p.op != DiffOp.Same

private fun groupRuns(pieces: List<DiffPiece>): List<DiffPiece> {
    val out = mutableListOf<DiffPiece>()
    var k = 0
    while (k < pieces.size) {
        val p = pieces[k]
        if (!isChange(p)) {
            out.push(DiffOp.Same, p.text)
            k++
            continue
        }
        val del = StringBuilder()
        val add = StringBuilder()
        while (k < pieces.size) {
            val q = pieces[k]
            when {
                q.op == DiffOp.Del -> del.append(q.text)
                q.op == DiffOp.Add -> add.append(q.text)
                isGap(q) && isChange(pieces.getOrNull(k + 1)) -> {
                    del.append(q.text)
                    add.append(q.text)
                }
                else -> break
            }
            k++
        }
        val dStr = del.toString()
        val aStr = add.toString()
        val lead = commonEdge(dStr, aStr, LEAD_SPACE_RE)
        val trail = commonEdge(dStr, aStr, TRAIL_SPACE_RE)
        out.push(DiffOp.Same, lead)
        if (dStr.length >= lead.length + trail.length) {
            out.push(DiffOp.Del, dStr.substring(lead.length, dStr.length - trail.length))
        }
        if (aStr.length >= lead.length + trail.length) {
            out.push(DiffOp.Add, aStr.substring(lead.length, aStr.length - trail.length))
        }
        out.push(DiffOp.Same, trail)
    }
    return out
}

private fun commonEdge(a: String, b: String, edge: Regex): String {
    val x = edge.find(a)?.value.orEmpty()
    val y = edge.find(b)?.value.orEmpty()
    if (x.isEmpty() || y.isEmpty() || a == x || b == y) return ""
    return if (x.length <= y.length) x else y
}

/** How many separate places changed: a removal next to an insertion is one change. */
fun changeCount(before: String, after: String): Int {
    if (before == after) return 0
    var n = 0
    var inChange = false
    for (p in wordDiff(before, after)) {
        if (p.op == DiffOp.Same) {
            inChange = false
        } else if (!inChange) {
            n++
            inChange = true
        }
    }
    return n
}
