/*
 * How cmd+k matches what is typed. A term matches a text as a chain of word starts, in order ("zirkmcp" = Zirk|ular + MCP),
 * or as a plain substring. Every term has to match, in any order. Accents and case do not count.
 * The phone does the same (`ui/search/WordMatch.kt`); `android/parity/word-search.json` holds both to one list.
 */

/** A word of a text, folded, and where it starts in the folded text. */
type Word = { at: number; text: string }

/** Without accents, case kept: the words of a text are found before its capitals go. */
const bare = (text: string) => text.normalize('NFD').replace(/\p{M}/gu, '')

/** Words split on punctuation, camelCase and letter/digit borders. */
const WORD = /\p{Lu}+(?!\p{Ll})|\p{Lu}?\p{Ll}+|\p{N}+|\p{L}+/gu

const wordsOf = (text: string): Word[] => Array.from(text.matchAll(WORD), (m) => ({ at: m.index, text: m[0].toLowerCase() }))

/** A term as typed, and its letters and digits alone, which the chain is made of. */
type Term = { typed: string; letters: string }

const termsOf = (query: string): Term[] =>
  bare(query)
    .toLowerCase()
    .split(/\s+/)
    .filter(Boolean)
    .map((typed) => ({ typed, letters: typed.replace(/[^\p{L}\p{N}]/gu, '') || typed }))

/** Whether the letters are all there, in order. A chain and a substring both need it, and it costs far less. */
function within(letters: string, text: string): boolean {
  let at = -1
  for (let i = 0; i < letters.length; i++) {
    at = text.indexOf(letters[i]!, at + 1)
    if (at < 0) return false
  }
  return true
}

const sharedStart = (word: string, term: string, from: number) => {
  let n = 0
  while (n < word.length && from + n < term.length && word[n] === term[from + n]) n++
  return n
}

/** Long pieces, adjacent words and early words win; every extra piece costs. `skipped` counts from the previous piece. */
function pieceScore(word: string, length: number, first: boolean, skipped: number): number {
  const far = Math.min(skipped, 8)
  return length * length * 4 - 10 - (first ? far * 0.5 : far) + (length === word.length ? 3 : 0)
}

/** A piece apart from the one before needs two letters, and after a single letter there is none. The first may be anywhere. */
const shortestPiece = (next: boolean, tight: boolean) => (next ? 1 : tight ? Infinity : 2)

/** The best score of the term as a chain of word starts, or -Infinity when it is none. */
function chainScore(term: string, words: Word[]): number {
  const known = new Map<number, number>()
  // `tight`: the last piece was one letter. Single letters scattered over a title are noise: they only count next to their neighbour.
  const rest = (i: number, from: number, tight: boolean): number => {
    if (i === term.length) return 0
    const id = (i * (words.length + 1) + from) * 2 + (tight ? 1 : 0)
    const seen = known.get(id)
    if (seen !== undefined) return seen
    let best = -Infinity
    for (let k = from; k < words.length; k++) {
      const word = words[k]!.text
      const least = shortestPiece(i === 0 || k === from, tight)
      for (let length = sharedStart(word, term, i); length >= least; length--) {
        best = Math.max(best, rest(i + length, k + 1, length === 1) + pieceScore(word, length, i === 0, k - from))
      }
    }
    known.set(id, best)
    return best
  }
  return rest(0, 0, false)
}

/** The score of the term as a plain substring, lower inside a word than at its start, or -Infinity when it is not there. */
function substringScore(term: string, text: string, words: Word[]): number {
  const at = text.indexOf(term)
  if (at < 0) return -Infinity
  const atStart = words.some((w) => w.at === at)
  return term.length * term.length * 4 - 10 - (atStart ? 0 : 12) - Math.min(at / 20, 4)
}

/** How well the text matches all the terms, or null when one does not. Higher is better; no terms match everything alike. */
function score(terms: Term[], text: string): number | null {
  const kept = bare(text)
  const folded = kept.toLowerCase()
  if (!terms.every((t) => within(t.letters, folded))) return null
  const words = wordsOf(kept)
  let total = 0
  for (const { typed, letters } of terms) {
    const best = Math.max(chainScore(letters, words), substringScore(letters, folded, words), substringScore(typed, folded, words))
    if (best === -Infinity) return null
    total += best
  }
  return total
}

/** The items the query matches, the best first. Those that match alike keep the order they came in. */
export function bestMatches<T>(items: readonly T[], query: string, textOf: (item: T) => string): T[] {
  const terms = termsOf(query)
  return items
    .flatMap((item) => {
      const found = score(terms, textOf(item))
      return found === null ? [] : [{ item, found }]
    })
    .sort((a, b) => b.found - a.found)
    .map(({ item }) => item)
}

const plain = (text: string) => text.toLowerCase().replace(/[^\p{L}\p{N}]/gu, '')

/** Whether the query is this issue's key, with or without its dash, or its number alone. */
export function namesKey(query: string, key: string): boolean {
  const q = plain(query)
  return q === plain(key) || q === key.slice(key.indexOf('-') + 1)
}
