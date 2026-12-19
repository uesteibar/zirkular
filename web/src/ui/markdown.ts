/** A small Markdown subset: what agents and people write in issues and comments. */
import { fileIdOfUrl } from '../replica/files'

export type Inline =
  | { t: 'text'; text: string }
  | { t: 'br' }
  | { t: 'strong' | 'em'; children: Inline[] }
  | { t: 'code'; text: string }
  | { t: 'link'; href: string; children: Inline[] }
  | { t: 'mention'; id: string }
  | { t: 'issue'; key: string }
  /** A picture or video of one of the issue files; which one is told by the file's type. */
  | { t: 'file'; id: string; alt: string }

export type Block =
  | { t: 'p'; children: Inline[] }
  | { t: 'h'; level: number; children: Inline[] }
  | { t: 'ul' | 'ol'; items: Inline[][] }
  | { t: 'quote'; children: Inline[] }
  | { t: 'tasks'; items: { checked: boolean; children: Inline[] }[] }
  | { t: 'pre'; text: string; lang?: string }
  | { t: 'hr' }

const SAFE_HREF = /^(https?:\/\/|mailto:|\/)/i
const FENCE = '```'
const BULLET = /^\s*[-*]\s+(.*)$/
const NUMBERED = /^\s*\d+[.)]\s+(.*)$/
const TASK = /^\s*[-*]\s+\[([ xX])\]\s+(.*)$/
const RULE = /^\s*([-*_])(\s*\1){2,}\s*$/
const HEADING = /^(#{1,4})\s+(.*)$/
const QUOTE = /^>\s?(.*)$/

// One alternative per inline form; the first that matches at the earliest position wins.
const INLINE =
  /@\{(\w+)\}|`([^`\n]+)`|\*\*(.+?)\*\*|(?<![*\w])\*(?!\s)(.+?)(?<!\s)\*(?![*\w])|\[([^\]\n]+)\]\(([^)\s]+)\)|(?<![\w-])([A-Z][A-Z0-9]{1,9}-\d+)(?![\w-])|!\[([^\]\n]*)\]\(([^)\s]+)\)|(?<!\w)([hH][tT][tT][pP][sS]?:\/\/[^\s<>"'`]+)/

/** A bare URL leaves its sentence punctuation and any unmatched closing paren in the surrounding text. */
function trimUrl(raw: string): string {
  let url = raw
  for (;;) {
    const next = url.replace(/[.,;:!?]$/, '')
    if (next !== url) {
      url = next
      continue
    }
    if (url.endsWith(')')) {
      const open = url.split('(').length - 1
      const close = url.split(')').length - 1
      if (close > open) {
        url = url.slice(0, -1)
        continue
      }
    }
    return url
  }
}

export function parseInline(src: string, autolink = true): Inline[] {
  const out: Inline[] = []
  let rest = src
  while (rest) {
    const m = INLINE.exec(rest)
    if (!m) break
    if (m.index) out.push({ t: 'text', text: rest.slice(0, m.index) })
    let consumed = m[0].length
    if (m[1] !== undefined) out.push({ t: 'mention', id: m[1] })
    else if (m[2] !== undefined) out.push({ t: 'code', text: m[2] })
    else if (m[3] !== undefined) out.push({ t: 'strong', children: parseInline(m[3], autolink) })
    else if (m[4] !== undefined) out.push({ t: 'em', children: parseInline(m[4], autolink) })
    else if (m[7] !== undefined) out.push({ t: 'issue', key: m[7] })
    else if (m[9] !== undefined) out.push(image(m[0], m[8]!, m[9]))
    else if (m[10] !== undefined) {
      if (!autolink) out.push({ t: 'text', text: m[0] })
      else {
        const url = trimUrl(m[10])
        consumed = url.length
        if (SAFE_HREF.test(url)) out.push({ t: 'link', href: url, children: [{ t: 'text', text: url }] })
        else out.push({ t: 'text', text: url })
      }
    } else if (m[6] !== undefined) {
      if (SAFE_HREF.test(m[6])) out.push({ t: 'link', href: m[6], children: unissue(parseInline(m[5]!, false)) })
      else out.push({ t: 'text', text: m[0] })
    } else out.push({ t: 'text', text: m[0] })
    rest = rest.slice(m.index + consumed)
  }
  if (rest) out.push({ t: 'text', text: rest })
  return merge(out)
}

/**
 * `![alt](url)` shows a picture only for one of our own files. Any other address stays a link the reader may follow:
 * nothing is fetched from a page the writer chose just because it was read.
 */
function image(whole: string, alt: string, url: string): Inline {
  const id = fileIdOfUrl(url)
  if (id) return { t: 'file', id, alt }
  if (SAFE_HREF.test(url)) return { t: 'link', href: url, children: [{ t: 'text', text: alt || url }] }
  return { t: 'text', text: whole }
}

/** A link's label is not a place for another link: a key in it stays text. */
const unissue = (parts: Inline[]): Inline[] => merge(parts.map((p): Inline => (p.t === 'issue' ? { t: 'text', text: p.key } : p)))

/** Neighbouring plain text runs read as one. */
function merge(parts: Inline[]): Inline[] {
  const out: Inline[] = []
  for (const p of parts) {
    const last = out[out.length - 1]
    if (p.t === 'text' && last?.t === 'text') last.text += p.text
    else out.push(p)
  }
  return out
}

/** Lines of one paragraph, joined by hard breaks. */
function lines(src: string[]): Inline[] {
  return src.flatMap((l, k) => (k ? [{ t: 'br' } as Inline, ...parseInline(l)] : parseInline(l)))
}

export function parseMarkdown(src: string): Block[] {
  const blocks: Block[] = []
  const input = src.replace(/\r\n?/g, '\n').split('\n')
  let para: string[] = []
  const flush = () => {
    if (para.length) blocks.push({ t: 'p', children: lines(para) })
    para = []
  }

  for (let k = 0; k < input.length; k++) {
    const line = input[k]!
    if (line.trim().startsWith(FENCE)) {
      flush()
      const lang = line.trim().slice(FENCE.length).trim().split(/\s+/)[0]
      const body: string[] = []
      for (k++; k < input.length && !input[k]!.trim().startsWith(FENCE); k++) body.push(input[k]!)
      blocks.push(lang ? { t: 'pre', text: body.join('\n'), lang } : { t: 'pre', text: body.join('\n') })
      continue
    }
    if (!line.trim()) {
      flush()
      continue
    }
    if (RULE.test(line)) {
      flush()
      blocks.push({ t: 'hr' })
      continue
    }
    const heading = HEADING.exec(line)
    if (heading) {
      flush()
      blocks.push({ t: 'h', level: heading[1]!.length, children: parseInline(heading[2]!) })
      continue
    }
    if (TASK.test(line)) {
      flush()
      const items: { checked: boolean; children: Inline[] }[] = []
      for (; k < input.length && TASK.test(input[k]!); k++) {
        const t = TASK.exec(input[k]!)!
        items.push({ checked: t[1] !== ' ', children: parseInline(t[2]!) })
      }
      k--
      blocks.push({ t: 'tasks', items })
      continue
    }
    const list = BULLET.test(line) ? { t: 'ul' as const, re: BULLET } : NUMBERED.test(line) ? { t: 'ol' as const, re: NUMBERED } : null
    if (list) {
      flush()
      const items: Inline[][] = []
      for (; k < input.length && list.re.test(input[k]!); k++) items.push(parseInline(list.re.exec(input[k]!)![1]!))
      k--
      blocks.push({ t: list.t, items })
      continue
    }
    const quote = QUOTE.exec(line)
    if (quote) {
      flush()
      const body: string[] = []
      for (; k < input.length && QUOTE.test(input[k]!); k++) body.push(QUOTE.exec(input[k]!)![1]!)
      k--
      blocks.push({ t: 'quote', children: lines(body) })
      continue
    }
    para.push(line)
  }
  flush()
  return blocks
}
