import { wordDiff, wordDiffCells, type DiffPiece } from '../decision/diff'

/** A changed place with the lines around it, or `gap` for unchanged lines that are left out. */
export type DiffRow = DiffPiece[] | 'gap'

/* The phone has the same rules and numbers (ui/issue/EditDiff.kt); android/parity/description-diff.json holds both to them. */

/** The most cells the line table may have. Over it, everything between the shared start and end is one changed run. */
const MAX_LINE_CELLS = 4_000_000
/** The most cells the word tables of one edit may have together. A run that does not fit shows whole lines. */
const MAX_WORD_CELLS = 2_000_000
/**
 * A rewritten run keeps only stray words, and showing them where they fell chops both texts up.
 * From this many characters (spaces aside) on the shorter side, a run that keeps less than this
 * share of them shows whole lines instead.
 */
const REWRITE_MIN_CHARS = 40
const REWRITE_KEPT_SHARE = 0.3

const solid = (text: string) => text.replace(/\s+/g, '').length

function isRewrite(pieces: DiffPiece[], del: string, add: string): boolean {
  const short = Math.min(solid(del), solid(add))
  const kept = pieces.reduce((n, p) => (p.op === 'same' ? n + solid(p.text) : n), 0)
  return short >= REWRITE_MIN_CHARS && kept < short * REWRITE_KEPT_SHARE
}

/** The lines of a text. An empty text has none; line endings and empty lines at the end do not count. */
function lines(text: string): string[] {
  const t = text.replace(/\r\n/g, '\n').replace(/\n+$/, '')
  return t ? t.split('\n') : []
}

/** A line both texts have (`same`), or a run of lines where they differ. */
type Segment = { same: string } | { del: string[]; add: string[] }

/** The two texts lined up by lines, from the longest common subsequence. */
function segments(a: string[], b: string[]): Segment[] {
  let head = 0
  while (head < a.length && head < b.length && a[head] === b[head]) head++
  let tail = 0
  while (tail < a.length - head && tail < b.length - head && a[a.length - 1 - tail] === b[b.length - 1 - tail]) tail++
  const x = a.slice(head, a.length - tail)
  const y = b.slice(head, b.length - tail)

  const out: Segment[] = a.slice(0, head).map((same) => ({ same }))
  let run: { del: string[]; add: string[] } | null = null
  const changed = () => {
    if (!run) out.push((run = { del: [], add: [] }))
    return run
  }
  let i = 0
  let j = 0
  if (x.length * y.length <= MAX_LINE_CELLS) {
    // lcs[i][j]: how many lines x[i..] and y[j..] have in common, in order.
    const lcs = Array.from({ length: x.length + 1 }, () => new Int32Array(y.length + 1))
    for (let p = x.length - 1; p >= 0; p--)
      for (let q = y.length - 1; q >= 0; q--)
        lcs[p]![q] = x[p] === y[q] ? lcs[p + 1]![q + 1]! + 1 : Math.max(lcs[p + 1]![q]!, lcs[p]![q + 1]!)
    while (i < x.length && j < y.length) {
      if (x[i] === y[j]) {
        out.push({ same: x[i]! })
        run = null
        i++
        j++
      } else if (lcs[i + 1]![j]! >= lcs[i]![j + 1]!) changed().del.push(x[i++]!)
      else changed().add.push(y[j++]!)
    }
  }
  // Not `push(...rest)`: a long run would overflow the call stack.
  while (i < x.length) changed().del.push(x[i++]!)
  while (j < y.length) changed().add.push(y[j++]!)
  for (const same of a.slice(a.length - tail)) out.push({ same })
  return out
}

/** Which segments show: every change, and the unchanged lines around it out to the nearest one that is not blank. */
function shown(all: Segment[]): boolean[] {
  const out = all.map((s) => !('same' in s))
  all.forEach((segment, at) => {
    if ('same' in segment) return
    for (const step of [-1, 1]) {
      for (let k = at + step; k >= 0 && k < all.length; k += step) {
        const near = all[k]!
        if (!('same' in near)) break
        out[k] = true
        if (near.same.trim()) break
      }
    }
  })
  return out
}

function join(out: DiffPiece[], op: DiffPiece['op'], text: string) {
  const last = out[out.length - 1]
  if (last?.op === op) last.text += text
  else if (text) out.push({ op, text })
}

/**
 * What an edit of a description changed, over its Markdown source: diffed by lines, then by words inside each
 * changed run. No rows when nothing changed.
 */
export function editDiff(before: string, after: string): DiffRow[] {
  const all = segments(lines(before), lines(after))
  if (all.every((s) => 'same' in s)) return []
  const show = shown(all)
  const rows: DiffRow[] = []
  let hunk: DiffPiece[] | null = null
  let cells = MAX_WORD_CELLS
  all.forEach((segment, at) => {
    if (!show[at]) {
      if (rows[rows.length - 1] !== 'gap') rows.push('gap')
      hunk = null
      return
    }
    if (hunk) join(hunk, 'same', '\n')
    else rows.push((hunk = []))
    if ('same' in segment) return join(hunk, 'same', segment.same)
    const del = segment.del.join('\n')
    const add = segment.add.join('\n')
    const cost = segment.del.length && segment.add.length ? wordDiffCells(del, add) : 0
    if (cost && cost <= cells) {
      cells -= cost
      const pieces = wordDiff(del, add)
      if (!isRewrite(pieces, del, add)) {
        for (const p of pieces) join(hunk, p.op, p.text)
        return
      }
    }
    if (segment.del.length) join(hunk, 'del', del)
    if (segment.del.length && segment.add.length) join(hunk, 'same', '\n')
    if (segment.add.length) join(hunk, 'add', add)
  })
  return rows
}
