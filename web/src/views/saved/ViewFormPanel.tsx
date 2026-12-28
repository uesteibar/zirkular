import { useEffect, useRef, type FormEvent } from 'react'
import { createPortal } from 'react-dom'
import { useNavigate } from 'react-router'
import { VIEW_NAME_MAX } from '../../replica/viewActions'
import { path } from '../../shell/routes'
import { usePhone } from '../../ui/state'
import { FilterChips } from './FilterChips'
import { focusOpener } from './focus'
import { cancelForm, setFormName, submitForm, type ViewForm } from './page'
import { targetOf } from './usePage'

const WORDS = { new: { title: 'New view', submit: 'Create view' }, edit: { title: 'Edit view', submit: 'Save view' } } as const
const AS_SHEET = { className: 'modal modal-sm dialog-sheet vform', role: 'dialog', 'aria-modal': true } as const
const AS_CARD = { className: 'vform', role: 'form' } as const
const LAYERS = '[role="dialog"], [role="alertdialog"]'

/** Escape cancels, unless it is for something open over the form. */
function useCancelOnEscape(own: { current: HTMLElement | null }) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || e.defaultPrevented) return
      if ([...document.querySelectorAll(LAYERS)].some((el) => el !== own.current)) return
      e.preventDefault()
      cancelForm()
    }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [own])
}

/** Names a view: a new one, or one that is edited. The list behind it follows its filters. A sheet on a phone. */
export function ViewFormPanel({ form, count }: { form: ViewForm; count: number }) {
  const { mode, name, filters, busy, opener } = form
  const navigate = useNavigate()
  const sheet = usePhone()
  const own = useRef<HTMLFormElement>(null)
  const input = useRef<HTMLInputElement>(null)
  useCancelOnEscape(own)
  useEffect(() => {
    input.current?.focus({ preventScroll: true })
    input.current?.select()
  }, [])
  useEffect(() => () => focusOpener(opener), [opener])

  const save = async (e: FormEvent) => {
    e.preventDefault()
    const id = await submitForm()
    if (id && id !== form.viewId) void navigate(path.view(form.projectId, id))
  }
  const { title, submit } = WORDS[mode]
  const panel = (
    <form ref={own} {...(sheet ? AS_SHEET : AS_CARD)} aria-label={title} onSubmit={(e) => void save(e)}>
      {sheet && <div className="modal-h">{title}</div>}
      <input ref={input} className="vform-name" value={name} onChange={(e) => setFormName(e.target.value)} placeholder="View name" aria-label="View name" autoComplete="off" maxLength={VIEW_NAME_MAX} />
      <div className="vform-filters">
        <FilterChips filters={filters} target={targetOf(form)} labeled />
        <span className="vform-count" role="status">
          {count} {count === 1 ? 'issue' : 'issues'}
        </span>
      </div>
      <div className="vform-acts">
        <button type="button" className="btn" onClick={cancelForm}>
          Cancel
        </button>
        <button type="submit" className="btn primary" disabled={!name.trim() || busy}>
          {submit}
        </button>
      </div>
    </form>
  )
  if (!sheet) return panel
  return createPortal(
    <>
      <div className="scrim" onClick={cancelForm} />
      {panel}
    </>,
    document.body,
  )
}
