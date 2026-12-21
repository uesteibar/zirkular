import { lazy, Suspense, useEffect, useRef, useState, type KeyboardEvent } from 'react'
import { startEditing, stopEditing, useEditing } from '../editor/editing'
import { useTextAutosave } from '../editor/useTextAutosave'
import type { Issue } from '../replica/types'
import { useAutoGrow } from '../ui/autogrow'
import { Rich } from '../ui/rich'
import { Clamp, DESCRIPTION_LINES } from '../ui/Clamp'
import { DESCRIPTION_PLACEHOLDER } from '../editor/placeholder'

const KEY_ENTER = 'Enter'
const KEY_ESCAPE = 'Escape'
const IDLE_PRELOAD_MS = 300

// ───────────────────────────── title ─────────────────────────────

export function TitleEdit({ issue }: { issue: Issue }) {
  const [draft, setDraft] = useState<string | null>(null)
  const focused = useRef(false)
  const ref = useRef<HTMLTextAreaElement>(null)
  const stored = useRef(issue.title)
  stored.current = issue.title
  const save = useTextAutosave(issue.key, 'title')
  const text = draft ?? issue.title
  useAutoGrow(ref, text)

  // Once the replica says what was typed, the box goes back to showing the replica.
  useEffect(() => {
    if (draft !== null && !focused.current && draft.trim() === issue.title) setDraft(null)
  }, [draft, issue.title])

  const focus = useEditing((s) => s.field === 'title')
  useEffect(() => {
    if (!focus) return
    stopEditing()
    const el = ref.current
    el?.focus({ preventScroll: true })
    el?.setSelectionRange(el.value.length, el.value.length)
  }, [focus])

  const onChange = (value: string) => {
    const next = value.replace(/\n/g, ' ')
    setDraft(next)
    // An emptied title saves nothing new: what was saved last stays.
    save.change(next.trim() || stored.current)
  }
  const onKey = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === KEY_ENTER) {
      e.preventDefault()
      if (e.nativeEvent.isComposing) return
      startEditing('description', 'start')
    } else if (e.key === KEY_ESCAPE) {
      e.preventDefault()
      e.currentTarget.blur()
    }
  }
  return (
    <h1 className="issue-title">
      <textarea
        ref={ref}
        rows={1}
        value={text}
        aria-label="Title"
        spellCheck
        onFocus={() => {
          focused.current = true
          setDraft((d) => d ?? issue.title)
        }}
        onChange={(e) => onChange(e.target.value)}
        onKeyDown={onKey}
        onBlur={() => {
          focused.current = false
          // An empty title is not saved: the last saved one comes back, without a word.
          if (!text.trim()) return setDraft(null)
          void save.flush().then(() => setDraft((d) => (d !== null && d.trim() === stored.current ? null : d)))
        }}
      />
    </h1>
  )
}

// ─────────────────────────── description ───────────────────────────

const loadEditor = () => import('./DescriptionEdit')
const LazyDescriptionEdit = lazy(loadEditor)

/** Starts fetching the editor's code. Safe to call again: the module is fetched once. */
export const preloadEditor = () => void loadEditor()

/** The description as text, looking exactly as it does while edited. It stands in until the editor's code has arrived. */
function StaticDescription({ issue }: { issue: Issue }) {
  return (
    <div className="desc ed-desc" onPointerEnter={preloadEditor} onClick={() => startEditing('description')}>
      {issue.description ? <Rich text={issue.description} /> : <p className="no-desc">{DESCRIPTION_PLACEHOLDER}</p>}
    </div>
  )
}

/** The description editor is its own chunk: it loads when the issue page is idle, so a click lands in an editor that is already there. */
export function DescriptionEdit({ issue }: { issue: Issue }) {
  useEffect(() => {
    const idle = window.requestIdleCallback ?? ((cb: () => void) => window.setTimeout(cb, IDLE_PRELOAD_MS))
    const cancel = window.cancelIdleCallback ?? window.clearTimeout
    const id = idle(preloadEditor)
    return () => cancel(id)
  }, [])
  return (
    <Clamp lines={DESCRIPTION_LINES} className="clamp-desc">
      <Suspense fallback={<StaticDescription issue={issue} />}>
        <LazyDescriptionEdit issue={issue} />
      </Suspense>
    </Clamp>
  )
}
