export type DiffPiece = { op: 'same' | 'add' | 'del'; text: string }

/** Words, runs of spaces, and each line break on its own. */
const tokens = (s: string) => s.match(/\n|[^\S\n]+|\S+/g) ?? []

/** The cells of the table `wordDiff` fills for these two texts: what it costs. */
export const wordDiffCells = (before: string, after: string) => tokens(before).length * tokens(after).length

/**
 * A word-level diff for the drafts a human edits before approving. Plain LCS: drafts are a
 * few hundred words. Equal text is matched as early as possible, and a replacement reads
 * removal first.
 */
export function wordDiff(before: string, after: string): DiffPiece[] {
  const a = tokens(before)
  const b = tokens(after)
  // lcs[i][j]: the longest common run of a[i..] and b[j..].
  const lcs = Array.from({ length: a.length + 1 }, () => new Array<number>(b.length + 1).fill(0))
  for (let i = a.length - 1; i >= 0; i--)
    for (let j = b.length - 1; j >= 0; j--)
      lcs[i]![j] = a[i] === b[j] ? lcs[i + 1]![j + 1]! + 1 : Math.max(lcs[i + 1]![j]!, lcs[i]![j + 1]!)

  const raw: DiffPiece[] = []
  const push = pusher(raw)
  let i = 0
  let j = 0
  while (i < a.length || j < b.length) {
    if (i < a.length && j < b.length && a[i] === b[j]) {
      push('same', a[i]!)
      i++
      j++
    } else if (j >= b.length || (i < a.length && lcs[i + 1]![j]! >= lcs[i]![j + 1]!)) push('del', a[i++]!)
    else push('add', b[j++]!)
  }
  return groupRuns(raw)
}

function pusher(out: DiffPiece[]) {
  return (op: DiffPiece['op'], text: string) => {
    if (!text) return
    const last = out[out.length - 1]
    if (last?.op === op) last.text += text
    else out.push({ op, text })
  }
}

const isGap = (p: DiffPiece | undefined) => p?.op === 'same' && /^[^\S\n]+$/.test(p.text)
const isChange = (p: DiffPiece | undefined) => !!p && p.op !== 'same'

/**
 * LCS happily matches the spaces inside a rewritten phrase, which reads as for→it the→cost.
 * Fold such spaces into the change so a phrase shows as one removal and one addition; the
 * whitespace both sides share at the edges goes back to the unchanged text.
 */
function groupRuns(pieces: DiffPiece[]): DiffPiece[] {
  const out: DiffPiece[] = []
  const push = pusher(out)
  for (let k = 0; k < pieces.length; k++) {
    const p = pieces[k]!
    if (!isChange(p)) {
      push('same', p.text)
      continue
    }
    let del = ''
    let add = ''
    for (; k < pieces.length; k++) {
      const q = pieces[k]!
      if (q.op === 'del') del += q.text
      else if (q.op === 'add') add += q.text
      else if (isGap(q) && isChange(pieces[k + 1])) {
        del += q.text
        add += q.text
      } else break
    }
    k--
    const lead = commonEdge(del, add, /^[^\S\n]+/)
    const trail = commonEdge(del, add, /[^\S\n]+$/)
    push('same', lead)
    push('del', del.slice(lead.length, del.length - trail.length))
    push('add', add.slice(lead.length, add.length - trail.length))
    push('same', trail)
  }
  return out
}

/** The whitespace both texts share at one edge. */
function commonEdge(a: string, b: string, edge: RegExp): string {
  const x = a.match(edge)?.[0] ?? ''
  const y = b.match(edge)?.[0] ?? ''
  if (!x || !y || a === x || b === y) return ''
  return x.length <= y.length ? x : y
}

/** How many separate places changed: a removal next to an insertion is one change. */
export function changeCount(before: string, after: string): number {
  let n = 0
  let inChange = false
  for (const p of wordDiff(before, after)) {
    if (p.op === 'same') inChange = false
    else if (!inChange) {
      n++
      inChange = true
    }
  }
  return n
}
