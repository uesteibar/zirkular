import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { useNavigate } from 'react-router'
import { create } from 'zustand'
import { api, type RecurrencePatch, type RecurrencePreview } from '../api'
import { startAction } from '../shell/action'
import { createRecurrence, deleteRecurrence, updateRecurrence } from '../replica/recurrenceActions'
import { useReplica } from '../replica/store'
import type { Issue, Recurrence } from '../replica/types'
import { path } from '../shell/routes'
import { Icon } from './icons'
import { closeMenu, MENU_OPEN_ATTR } from './menu'
import { boundsFor, popoverLeft } from './place'
import { canSet, createPreviewer, formOf, nextRows, NO_PREVIEW, repeatPresets, TIME_ZONES, type PreviewState } from './repeat'
import { isMobile } from './state'
import { useEscapeLayer } from './useEscape'
import { showToast, showUndo } from './toast'

const TITLE = 'Repeat'
export const REPEAT_PLACEHOLDER = 'every weekday at 9 · 0 9 * * 1-5 · FREQ=…'
const ZONE_TITLE = 'Time zone'

/** A rule for something that does not repeat yet, such as the new-issue dialog: the picker reports it and writes nothing. */
export type RepeatDraft = { text: string; tz: string | null; preview: RecurrencePreview }

/**
 * What the picker sets: a draft, an issue that does not repeat yet (it becomes the first copy), or a recurrence.
 * `copy` is the issue whose page opened it: the picker then also offers the recurring issue and stopping it.
 */
export type RepeatTarget =
  | { kind: 'draft'; value: RepeatDraft | null; onChoose: (draft: RepeatDraft | null) => void }
  | { kind: 'issue'; key: string }
  | { kind: 'recurrence'; id: string; copy?: string }

/** `n` counts the openings, so a picker opened again starts afresh. */
type Open = { target: RepeatTarget; anchor: Element; rect: DOMRect; n: number }
export const useRepeatPicker = create<{ open: Open | null; opened: number }>(() => ({ open: null, opened: 0 }))

/** Hangs the Repeat picker from the control that opened it; a second press on that control closes it. */
export function openRepeat(anchor: Element, target: RepeatTarget) {
  const { open } = useRepeatPicker.getState()
  if (open?.anchor === anchor) return closeRepeat()
  closeMenu()
  open?.anchor.removeAttribute(MENU_OPEN_ATTR)
  anchor.setAttribute(MENU_OPEN_ATTR, '')
  useRepeatPicker.setState({ open: { target, anchor, rect: anchor.getBoundingClientRect(), n: useRepeatPicker.getState().opened + 1 }, opened: useRepeatPicker.getState().opened + 1 })
}

export function closeRepeat() {
  const { open } = useRepeatPicker.getState()
  if (!open) return
  open.anchor.removeAttribute(MENU_OPEN_ATTR)
  useRepeatPicker.setState({ open: null })
}

/** The one open Repeat picker. Mounted once, near the root. */
export function RepeatPickerHost() {
  const open = useRepeatPicker((s) => s.open)
  return open ? <Picker key={open.n} open={open} /> : null
}

/** Where the field starts: the rule as set, or empty. */
function useStart(target: RepeatTarget) {
  const rec = useReplica((s) => (target.kind === 'recurrence' ? s.view.recurrences[target.id] : undefined))
  return target.kind === 'draft' ? { text: target.value?.text ?? '', tz: target.value?.tz ?? null } : { text: rec?.text ?? '', tz: rec?.tz ?? null }
}

/** The read of a rule whose picker is gone. A rule the server refuses now says so, with nothing to press. */
async function readAfterLeaving(cut: PreviewState): Promise<PreviewState> {
  try {
    const preview = await api.previewRecurrence({ text: cut.text.trim(), ...(cut.tz ? { tz: cut.tz } : {}) })
    return { ...cut, preview, problem: null, reading: false }
  } catch (e) {
    showToast(e instanceof Error ? e.message : 'Could not make it repeat', 'x')
    return cut
  }
}

/** Set was pressed: takes what the server read of the rule, closes the picker and writes it. */
export async function applyRepeat(
  target: RepeatTarget,
  { issue, rec }: { issue?: Issue; rec?: Recurrence },
  previewer: Pick<ReturnType<typeof createPreviewer>, 'now'>,
) {
  const act = startAction()
  let read = await previewer.now()
  // The picker goes with its workspace and stops the read it had running: what was set is read again.
  if (act.left() && read.reading) read = await readAfterLeaving(read)
  if (!canSet(read) || !read.preview) return
  const { preview } = read
  const text = read.text.trim()
  // A picker open after a switch is the other workspace's.
  if (!act.left()) closeRepeat()
  if (target.kind === 'draft') return target.onChoose({ text, tz: read.tz, preview })
  if (target.kind === 'issue' && issue) {
    const made = await createRecurrence(issue.project_id, { text, ...(read.tz ? { tz: read.tz } : {}), title: issue.title, from_issue: issue.key }, act)
    if (made && !act.left()) showToast(`${issue.key} repeats · ${made.sentence}`, 'repeat')
    return
  }
  if (target.kind === 'recurrence' && rec) {
    const patch: RecurrencePatch = {}
    if (text !== rec.text) patch.text = text
    if (preview.tz !== rec.tz) patch.tz = preview.tz
    if (Object.keys(patch).length) void updateRecurrence(rec.id, patch, preview, { act })
  }
}

function Picker({ open }: { open: Open }) {
  const { target } = open
  const isTop = useEscapeLayer()
  const navigate = useNavigate()
  const start = useStart(target)
  const issue = useReplica((s) => (target.kind === 'issue' ? s.view.issues[target.key] : undefined))
  const rec = useReplica((s) => (target.kind === 'recurrence' ? s.view.recurrences[target.id] : undefined))
  const gone = (target.kind === 'issue' && !issue) || (target.kind === 'recurrence' && !rec)
  const [state, setState] = useState<PreviewState>({ ...NO_PREVIEW, text: start.text, tz: start.tz })
  const [zones, setZones] = useState(false)
  const previewer = useMemo(() => createPreviewer((body, signal) => api.previewRecurrence(body, signal), setState), [])
  const ref = useRef<HTMLDivElement>(null)
  const sheet = isMobile()
  const [pos, setPos] = useState<{ left: number; top: number } | null>(null)
  const zonesRef = useRef(zones)
  zonesRef.current = zones

  useEffect(() => {
    if (start.text) previewer.type(start.text, start.tz)
    return previewer.stop
    // The field starts once, from the rule as it was when the picker opened.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  useLayoutEffect(() => {
    if (sheet || !ref.current) return
    const w = ref.current.offsetWidth
    const h = ref.current.offsetHeight
    const r = open.rect
    const below = r.bottom + 6
    const top = below + h > window.innerHeight - 8 && r.top - h - 6 > 8 ? r.top - h - 6 : below
    setPos({ left: popoverLeft(r, w, boundsFor(r)), top: Math.max(8, top) })
  }, [open, sheet, zones, state.preview, state.problem])

  useEffect(() => {
    ref.current?.querySelector<HTMLElement>('input')?.focus({ preventScroll: true })
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || !isTop()) return
      e.preventDefault()
      e.stopPropagation()
      if (zonesRef.current) setZones(false)
      else closeRepeat()
    }
    const onDown = (e: PointerEvent) => {
      const t = e.target as Node
      if (ref.current?.contains(t) || open.anchor.contains(t)) return
      closeRepeat()
    }
    document.addEventListener('keydown', onKey, true)
    document.addEventListener('pointerdown', onDown, true)
    return () => {
      document.removeEventListener('keydown', onKey, true)
      document.removeEventListener('pointerdown', onDown, true)
    }
  }, [open.anchor, isTop])

  // An issue or recurrence deleted from elsewhere takes its picker with it.
  useEffect(() => {
    if (gone) closeRepeat()
  }, [gone])

  const type = (text: string, tz = state.tz) => previewer.type(text, tz)
  const fill = (text: string) => {
    type(text)
    ref.current?.querySelector<HTMLElement>('input')?.focus({ preventScroll: true })
  }
  const pickZone = (tz: string) => {
    setZones(false)
    type(state.text, tz)
  }

  const set = () => applyRepeat(target, { issue, rec }, previewer)

  const extras: Extra[] = []
  if (target.kind === 'draft' && target.value)
    extras.push({ icon: 'x', label: 'Remove repeat', run: () => (closeRepeat(), target.onChoose(null)) })
  if (target.kind === 'recurrence' && target.copy && rec) {
    extras.push({ icon: 'arrow-up-right', label: 'Open recurring issue', run: () => (closeRepeat(), navigate(path.recurrence(rec.project_id, rec.id))) })
    extras.push({
      icon: 'x',
      label: 'Stop repeating',
      run: () => {
        closeRepeat()
        const handle = deleteRecurrence(rec.id)
        if (handle) showUndo(`${rec.template.title} stopped repeating`, 'trash-2', handle)
      },
    })
  }

  return createPortal(
    <>
      {sheet && <div className="menu-scrim" />}
      <div
        ref={ref}
        className={'pop rep-pop' + (sheet ? ' pop-sheet' : '')}
        role="dialog"
        aria-label={zones ? ZONE_TITLE : TITLE}
        style={sheet ? undefined : { left: pos?.left ?? -9999, top: pos?.top ?? -9999 }}
      >
        {zones ? (
          <ZoneList current={state.preview?.tz ?? state.tz} sheet={sheet} onPick={pickZone} onBack={() => setZones(false)} />
        ) : (
          <RepeatForm
            state={state}
            today={new Date()}
            sheet={sheet}
            extras={extras}
            onText={type}
            onFill={fill}
            onZones={() => setZones(true)}
            onSet={() => void set()}
            onCancel={closeRepeat}
          />
        )}
      </div>
    </>,
    document.body,
  )
}

export type Extra = { icon: string; label: string; run: () => void }

type FormProps = {
  state: PreviewState
  today: Date
  sheet: boolean
  extras: Extra[]
  onText: (text: string) => void
  onFill: (text: string) => void
  onZones: () => void
  onSet: () => void
  onCancel: () => void
}

/** The field, what the server read of it (or why it could not), and Set. */
export function RepeatForm({ state, today, sheet, extras, onText, onFill, onZones, onSet, onCancel }: FormProps) {
  const empty = !state.text.trim()
  return (
    <>
      {sheet && <div className="msheet-h">{TITLE}</div>}
      <div className="rep-in">
        <Icon name="repeat" size="sm" />
        <input
          value={state.text}
          placeholder={REPEAT_PLACEHOLDER}
          aria-label="Repeat rule"
          spellCheck={false}
          autoComplete="off"
          enterKeyHint="done"
          onChange={(e) => onText(e.target.value)}
          onKeyDown={(e) => {
            if (e.key !== 'Enter') return
            e.preventDefault()
            onSet()
          }}
        />
      </div>
      <div className="rep-body" aria-live="polite">
        {empty ? (
          repeatPresets(today).map((p) => (
            <button key={p.text} type="button" className="mi rep-row" onClick={() => onFill(p.text)}>
              <span className="mi-lead">
                <Icon name="repeat" size="sm" />
              </span>
              <span className="mi-l">{p.label}</span>
              <span className="mi-note mono">{p.text}</span>
            </button>
          ))
        ) : state.problem ? (
          <>
            <div className="rep-err" role="alert">
              <div className="rep-et">
                <Icon name="circle-alert" size="sm" />
                <span>{state.problem.headline}</span>
              </div>
              {state.problem.examples.length > 0 && <div className="rep-eh">These work:</div>}
            </div>
            {state.problem.examples.map((x) => (
              <button key={x.text} type="button" className="mi rep-row" onClick={() => onFill(x.text)}>
                <span className="mi-lead">
                  <Icon name="corner-down-left" size="sm" />
                </span>
                <span className="mi-l mono">{x.text}</span>
                <span className="mi-note">{x.form}</span>
              </button>
            ))}
          </>
        ) : state.preview ? (
          <>
            <div className="rep-sum">
              <div className="rep-sen">{state.preview.sentence}</div>
              <div className="rep-meta">
                <button type="button" className="chip rep-tz" aria-label={`Time zone: ${state.preview.tz}`} onClick={onZones}>
                  <Icon name="globe" size="sm" />
                  {state.preview.tz}
                  <Icon name="chevron-down" size="sm" />
                </button>
                <span className="rep-form">Read as {formOf(state.text, state.preview.rule_kind)}</span>
              </div>
            </div>
            {state.preview.next.length > 0 && <div className="rep-h">Next</div>}
            {nextRows(state.preview.next, state.preview.tz).map((r) => (
              <div key={r.at} className="rep-d">
                <span className="w">{r.weekday}</span>
                <span>{r.day}</span>
                <span className="t">{r.time}</span>
              </div>
            ))}
          </>
        ) : (
          <div className="rep-reading">Reading…</div>
        )}
        {extras.length > 0 && (
          <>
            <div className="menu-sep" />
            {extras.map((x) => (
              <button key={x.label} type="button" className="mi rep-row" onClick={x.run}>
                <span className="mi-lead">
                  <Icon name={x.icon} size="sm" />
                </span>
                <span className="mi-l">{x.label}</span>
              </button>
            ))}
          </>
        )}
      </div>
      <div className="rep-f">
        <span className="sp" />
        {sheet && (
          <button type="button" className="btn lg" onClick={onCancel}>
            Cancel
          </button>
        )}
        <button type="button" className="btn primary lg" disabled={!canSet(state)} onClick={onSet}>
          Set <kbd className="key-hint">↵</kbd>
        </button>
      </div>
    </>
  )
}

/** Every IANA zone, searched by any part of its name; the first match is picked with Enter. */
function ZoneList({ current, sheet, onPick, onBack }: { current: string | null; sheet: boolean; onPick: (tz: string) => void; onBack: () => void }) {
  const [query, setQuery] = useState('')
  const words = query.toLowerCase().replace(/\s+/g, '_')
  const shown = words ? TIME_ZONES.filter((z) => z.toLowerCase().includes(words)) : TIME_ZONES
  const list = useRef<HTMLDivElement>(null)
  useEffect(() => {
    list.current?.querySelector('[aria-selected="true"]')?.scrollIntoView({ block: 'center' })
  }, [])
  return (
    <>
      {sheet && <div className="msheet-h">{ZONE_TITLE}</div>}
      <div className="rep-in">
        <button type="button" className="rep-back" aria-label="Back to the rule" onClick={onBack}>
          <Icon name="chevron-left" size="sm" />
        </button>
        <input
          autoFocus
          value={query}
          placeholder="Search time zones"
          aria-label="Search time zones"
          spellCheck={false}
          autoComplete="off"
          onChange={(e) => setQuery(e.target.value)}
          onKeyDown={(e) => {
            if (e.key !== 'Enter' || !shown[0]) return
            e.preventDefault()
            onPick(shown[0])
          }}
        />
      </div>
      <div ref={list} className="menu-list rep-zones" role="listbox" aria-label={ZONE_TITLE}>
        {shown.length === 0 && <div className="menu-empty">No zone matches</div>}
        {shown.map((z) => (
          <button key={z} type="button" role="option" aria-selected={z === current} className={'mi rep-row' + (z === current ? ' mi-on' : '')} onClick={() => onPick(z)}>
            <span className="mi-l">{z.replace(/_/g, ' ')}</span>
            {z === current && <Icon name="check" size="sm" />}
          </button>
        ))}
      </div>
    </>
  )
}
