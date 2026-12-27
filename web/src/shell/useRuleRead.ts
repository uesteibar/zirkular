import { useEffect, useState } from 'react'
import { api } from '../api'
import { createPreviewer } from '../ui/repeat'
import type { ReadRule } from './newIssueRepeat'

/** A rule to read, and the words it came from. */
export type Asked = Omit<ReadRule, 'preview'>

/** Answers once the rule now wanted is read, however it goes: false when the reader was stopped first. */
async function readWanted(previewer: ReturnType<typeof createPreviewer>, wanted: () => Asked | null, ask: (next: Asked | null) => void, stopped: () => boolean) {
  for (;;) {
    ask(wanted())
    const said = await previewer.now()
    if (stopped()) return false
    if (!said.reading && said.text === (wanted()?.rule ?? '')) return true
  }
}

/**
 * The server's reading of one rule at a time. The last answer stays while a newer rule is read; a rule that is refused,
 * or that cannot be read, leaves none.
 */
function createReader(onRead: (read: ReadRule | null) => void) {
  let asked: Asked | null = null
  let key = ''
  let failed = false
  let stopped = false
  let read: ReadRule | null = null
  const tell = (next: ReadRule | null) => {
    read = next
    onRead(next)
  }
  const previewer = createPreviewer(
    (body, signal) => api.previewRecurrence(body, signal),
    (s) => {
      if (s.reading) return
      failed = !!s.problem
      tell(s.preview && asked ? { ...asked, preview: s.preview } : null)
    },
  )
  /** Reads a rule that is new, or whose last read failed. It is read again on another day: its first day moves. */
  const ask = (next: Asked | null, today: string) => {
    stopped = false
    asked = next
    const wanted = next ? `${next.field} ${today} ${next.rule}` : ''
    if (wanted !== key || failed) {
      key = wanted
      previewer.type(next?.rule ?? '', null)
    } else if (next && read && read.words !== next.words) tell({ ...read, words: next.words })
  }
  return {
    ask,
    latest: () => read,
    settle: (wanted: () => Asked | null, today: string) => readWanted(previewer, wanted, (next) => ask(next, today), () => stopped),
    stop() {
      stopped = true
      key = ''
      previewer.stop()
    },
  }
}

/** `text` is all that is written: after a failed read, the next change of it tries again. */
export function useRuleRead(wanted: Asked | null, today: string, text: object) {
  const [read, setRead] = useState<ReadRule | null>(null)
  const [reader] = useState(() => createReader(setRead))
  useEffect(() => reader.ask(wanted, today), [reader, wanted?.field, wanted?.rule, wanted?.words, today, text]) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => reader.stop, [reader])
  return { read, latest: reader.latest, settle: reader.settle }
}
