import { lazy, Suspense, useEffect, useRef, type KeyboardEvent, type ReactNode } from 'react'
import { startEditing, stopEditing, useEditing } from '../editor/editing'
import type { TextField } from '../editor/textField'
import { issueWrite, useTextField } from '../editor/useTextField'
import { useReplica } from '../replica/store'
import { staysWaiting } from '../lazyChunk'
import type { Issue, Recurrence } from '../replica/types'
import { useAutoGrow } from '../ui/autogrow'
import { Rich } from '../ui/rich'
import { Clamp, DESCRIPTION_LINES } from '../ui/Clamp'
import { DESCRIPTION_PLACEHOLDER } from '../editor/placeholder'
import { Clash } from './Clash'

const KEY_ENTER = 'Enter'
const KEY_ESCAPE = 'Escape'
const IDLE_PRELOAD_MS = 300

// ───────────────────────────── title ─────────────────────────────

export function TitleEdit({ issue }: { issue: Issue }) {
  const history = useReplica((s) => s.view.history[issue.key])
  const text = useTextField({ id: issue.key, field: 'title', stored: issue.title, write: issueWrite(issue.key, 'title'), history })
  return <TitleField text={text} />
}

/**
 * A title edited in place, saved as it is typed. An emptied one is not saved: the last saved one comes back.
 * Enter goes on to the description; Escape leaves the box.
 */
export function TitleField({ text }: { text: TextField }) {
  const ref = useRef<HTMLTextAreaElement>(null)
  const value = text.shown()
  useAutoGrow(ref, value)

  const focus = useEditing((s) => s.field === 'title')
  useEffect(() => {
    if (!focus) return
    stopEditing()
    const el = ref.current
    el?.focus({ preventScroll: true })
    el?.setSelectionRange(el.value.length, el.value.length)
  }, [focus])

  const onChange = (next: string) => {
    const line = next.replace(/\n/g, ' ')
    text.type(line, line.trim() || null)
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
    <>
      <h1 className="issue-title">
        <textarea
          ref={ref}
          rows={1}
          value={value}
          aria-label="Title"
          spellCheck
          onFocus={() => text.focus()}
          onChange={(e) => onChange(e.target.value)}
          onKeyDown={onKey}
          onBlur={() => text.blur()}
        />
      </h1>
      <Clash field={text} plain />
    </>
  )
}

// ─────────────────────────── description ───────────────────────────

const loadEditor = () => import('./DescriptionEdit')
const LazyDescriptionEdit = lazy(() => staysWaiting(loadEditor))
const LazyRecurrenceDescriptionEdit = lazy(() => staysWaiting(loadEditor).then((m) => ({ default: m.RecurrenceDescriptionEdit })))

/** Starts fetching the editor's code. Safe to call again: the module is fetched once. */
export const preloadEditor = () => void loadEditor().catch(() => {})

/** The description as text, looking exactly as it does while edited. It stands in until the editor's code has arrived. */
function StaticDescription({ text }: { text: string }) {
  return (
    <div className="desc ed-desc" onPointerEnter={preloadEditor} onClick={() => startEditing('description')}>
      {text ? <Rich text={text} /> : <p className="no-desc">{DESCRIPTION_PLACEHOLDER}</p>}
    </div>
  )
}

/** The description editor is its own chunk: it loads when the issue page is idle, so a click lands in an editor that is already there. */
export function DescriptionEdit({ issue }: { issue: Issue }) {
  return (
    <LazyDescription text={issue.description}>
      <LazyDescriptionEdit issue={issue} />
    </LazyDescription>
  )
}

/** The same for a recurring issue's description. */
export function RecurrenceDescription({ rec }: { rec: Recurrence }) {
  return (
    <LazyDescription text={rec.template.description}>
      <LazyRecurrenceDescriptionEdit rec={rec} />
    </LazyDescription>
  )
}

function LazyDescription({ text, children }: { text: string; children: ReactNode }) {
  useEffect(() => {
    const idle = window.requestIdleCallback ?? ((cb: () => void) => window.setTimeout(cb, IDLE_PRELOAD_MS))
    const cancel = window.cancelIdleCallback ?? window.clearTimeout
    const id = idle(preloadEditor)
    return () => cancel(id)
  }, [])
  return (
    <Clamp lines={DESCRIPTION_LINES} className="clamp-desc">
      <Suspense fallback={<StaticDescription text={text} />}>{children}</Suspense>
    </Clamp>
  )
}
