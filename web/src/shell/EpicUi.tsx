import { useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent } from 'react'
import { createPortal } from 'react-dom'
import { matchPath, useNavigate } from 'react-router'
import { useReplica } from '../replica/store'
import type { Epic, Issue } from '../replica/types'
import { path } from './routes'
import { Icon } from '../ui/icons'
import { openMenu } from '../ui/menu'
import { boundsFor, popoverLeft } from '../ui/place'
import { isMobile } from '../ui/state'
import { useAutoGrow } from '../ui/autogrow'
import { showToast } from '../ui/toast'
import { deleteEpic, describeEpic, renameEpic, setEpicArchived } from '../replica/actions'
import { epicProgress } from '../replica/select'
import {
  askDeleteEpic,
  closeDeleteEpic,
  closeNewEpic,
  createEpicFor,
  editEpicField,
  epicIssueCount,
  renameEpicRow,
  stopEditingEpic,
  useEpicUi,
} from './epics'

const RENAME = 'rename'
const EDIT_DESCRIPTION = 'edit-description'
const DELETE = 'delete'
const ARCHIVE = 'archive'
const POPOVER_WIDTH = 360

function onEscape(close: () => void) {
  return (e: KeyboardEvent) => {
    if (e.key !== 'Escape') return
    e.preventDefault()
    e.stopPropagation()
    close()
  }
}

/** The `…` menu of an epic: on its page in the top bar, in the sidebar on a row. */
export function openEpicMenu(id: string, anchor: Element, where: 'page' | 'row') {
  const epic = useReplica.getState().view.epics[id]
  if (!epic) return
  openMenu(anchor, {
    sig: `epic-${where}-${id}`,
    kind: 'pick',
    title: epic.name,
    search: false,
    items: [
      { id: RENAME, label: 'Rename', lead: <Icon name="pencil" size="sm" /> },
      ...(where === 'page' ? [{ id: EDIT_DESCRIPTION, label: 'Edit description', lead: <Icon name="align-left" size="sm" /> }] : []),
      epic.archived
        ? { id: ARCHIVE, label: 'Unarchive epic', lead: <Icon name="archive-restore" size="sm" /> }
        : { id: ARCHIVE, label: 'Archive epic', lead: <Icon name="archive" size="sm" /> },
      { id: DELETE, label: 'Delete epic…', lead: <Icon name="trash-2" size="sm" /> },
    ],
    selected: () => [],
    onPick: (item) => {
      if (item === RENAME) {
        if (where === 'row') renameEpicRow(id)
        else editEpicField(id, 'name')
      } else if (item === EDIT_DESCRIPTION) editEpicField(id, 'description')
      else if (item === ARCHIVE) toggleEpicArchived(id)
      else askDeleteEpic(id)
    },
  })
}

/** Archive or unarchive at once; the toast's Undo sends the opposite write. */
export function toggleEpicArchived(id: string) {
  const archived = !useReplica.getState().view.epics[id]?.archived
  const pending = setEpicArchived(id, archived)
  if (pending) showToast(archived ? 'Epic archived' : 'Epic unarchived', archived ? 'archive' : 'archive-restore', () => void pending.undo())
}

/** Where the new epic goes: popover on a desktop, bottom sheet on a phone. */
export function NewEpicHost() {
  const req = useEpicUi((s) => s.creating)
  return req ? <NewEpic key={req.projectId + (req.assignKey ?? '')} req={req} /> : null
}

function NewEpic({ req }: { req: NonNullable<ReturnType<typeof useEpicUi.getState>['creating']> }) {
  const navigate = useNavigate()
  const project = useReplica((s) => s.view.projects[req.projectId])
  const [name, setName] = useState('')
  const [description, setDescription] = useState('')
  const [pos, setPos] = useState<{ left: number; top: number } | null>(null)
  const ref = useRef<HTMLDivElement>(null)
  const nameIn = useRef<HTMLInputElement>(null)
  const descIn = useRef<HTMLTextAreaElement>(null)
  useAutoGrow(descIn, description)
  const sheet = isMobile()
  const [busy, setBusy] = useState(false)
  const ready = !!name.trim() && !busy

  useLayoutEffect(() => {
    if (sheet || !req.anchor) return
    const r = req.anchor.getBoundingClientRect()
    setPos({ left: popoverLeft(r, POPOVER_WIDTH, boundsFor(r)), top: r.bottom + 6 })
  }, [req.anchor, sheet])
  useEffect(() => nameIn.current?.focus({ preventScroll: true }), [])
  useEffect(() => {
    if (sheet) return
    const onDown = (e: PointerEvent) => {
      if (!ref.current?.contains(e.target as Node) && !(e.target as Element).closest('.menu')) closeNewEpic()
    }
    document.addEventListener('pointerdown', onDown, true)
    return () => document.removeEventListener('pointerdown', onDown, true)
  }, [sheet])

  const create = async () => {
    if (!ready || busy) return
    setBusy(true)
    const id = await createEpicFor(req.projectId, name, description, req.assignKey)
    if (!id) return setBusy(false)
    closeNewEpic()
    if (!req.assignKey) void navigate(path.project(req.projectId, id))
  }
  const onEnter = (e: KeyboardEvent) => {
    if (e.key === 'Enter') {
      e.preventDefault()
      void create()
    }
  }
  const body = (
    <div ref={ref} className={sheet ? 'modal modal-sm dialog-sheet' : 'epic-pop'} role="dialog" aria-modal={sheet || undefined} aria-label="New epic" style={sheet ? undefined : { left: pos?.left ?? -9999, top: pos?.top ?? -9999 }} onKeyDown={onEscape(closeNewEpic)}>
      <div className="modal-h">New epic{project ? <span className="ep-in-project"> in {project.name}</span> : null}</div>
      <input ref={nameIn} className="title-in" value={name} onChange={(e) => setName(e.target.value)} onKeyDown={onEnter} placeholder="Epic name" aria-label="Name" autoComplete="off" maxLength={80} />
      <textarea ref={descIn} className="ep-desc-in" rows={1} value={description} onChange={(e) => setDescription(e.target.value)} onKeyDown={onEnter} placeholder="Description (optional)" aria-label="Description" maxLength={200} />
      <div className="modal-f">
        <span style={{ flex: 1 }} />
        <button className="btn" onClick={closeNewEpic}>
          Cancel
        </button>
        <button className="btn primary" disabled={!ready} onClick={() => void create()}>
          Create epic <kbd className="key-hint">↵</kbd>
        </button>
      </div>
    </div>
  )
  return createPortal(
    <>
      {sheet && <div className="scrim" onClick={closeNewEpic} />}
      {body}
    </>,
    document.body,
  )
}

/** An empty epic goes at once, Undo covers a slip; one with issues asks first. */
export function DeleteEpicHost() {
  const id = useEpicUi((s) => s.deleting)
  const epic = useReplica((s) => (id ? s.view.epics[id] : undefined))
  const navigate = useNavigate()
  const empty = !!epic && epicIssueCount(epic.id) === 0
  useEffect(() => {
    // Strict mode runs effects twice in development: the first run clears the request.
    if (epic && empty && useEpicUi.getState().deleting === epic.id) removeEpicNow(epic, navigate)
  }, [epic, empty, navigate])
  return epic && !empty ? <ConfirmDeleteEpic epic={epic} /> : null
}

function removeEpicNow(epic: Epic, navigate: ReturnType<typeof useNavigate>) {
  const here = matchPath('/project/:id/epic/:epicId', window.location.pathname)?.params.epicId === epic.id
  closeDeleteEpic()
  const pending = deleteEpic(epic.id)
  if (!pending) return
  if (here) void navigate(path.project(epic.project_id))
  showToast('Epic deleted', 'trash-2', () => void pending.undo())
}

function ConfirmDeleteEpic({ epic }: { epic: Epic }) {
  const navigate = useNavigate()
  const project = useReplica((s) => s.view.projects[epic.project_id])
  const count = epicIssueCount(epic.id)
  useEffect(() => {
    const onKey = (e: globalThis.KeyboardEvent) => e.key === 'Escape' && closeDeleteEpic()
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [])
  const go = () => removeEpicNow(epic, navigate)
  return (
    <>
      <div className="scrim" onClick={closeDeleteEpic} />
      <div className="modal modal-sm dialog-sheet" role="alertdialog" aria-modal="true" aria-label="Delete epic">
        <div className="confirm-body">
          <h3>Delete epic {epic.name}?</h3>
          <p>
            Its {count} {count === 1 ? 'issue stays' : 'issues stay'} in <b>{project?.name ?? 'the project'}</b> without an epic.
          </p>
        </div>
        <div className="modal-f">
          <span style={{ flex: 1 }} />
          <button className="btn" onClick={closeDeleteEpic} autoFocus>
            Cancel
          </button>
          <button className="btn danger" onClick={go}>
            Delete epic
          </button>
        </div>
      </div>
    </>
  )
}

/** A line of text that becomes an input in place. Enter or leaving saves, Escape puts it back. */
function InlineText({
  value,
  placeholder,
  label,
  className,
  required,
  editing,
  onEdit,
  onSave,
}: {
  value: string
  placeholder: string
  label: string
  className: string
  required?: boolean
  editing: boolean
  onEdit: () => void
  onSave: (to: string) => void
}) {
  if (!editing)
    return (
      <span className={className + ' ep-view' + (value ? '' : ' empty')} role="button" tabIndex={0} aria-label={`Edit ${label.toLowerCase()}`} onClick={onEdit} onKeyDown={(e) => e.key === 'Enter' && onEdit()}>
        {value || placeholder}
      </span>
    )
  return <InlineInput value={value} placeholder={placeholder} label={label} className={className} required={required} onSave={onSave} />
}

function InlineInput({ value, placeholder, label, className, required, onSave }: { value: string; placeholder: string; label: string; className: string; required?: boolean; onSave: (to: string) => void }) {
  const [text, setText] = useState(value)
  const ref = useRef<HTMLInputElement>(null)
  const settled = useRef(false)
  useEffect(() => {
    ref.current?.focus({ preventScroll: true })
    ref.current?.select()
  }, [])
  const finish = (save: boolean) => {
    if (settled.current) return
    const to = text.trim()
    if (save && required && !to) return
    settled.current = true
    stopEditingEpic()
    if (save && to !== value) onSave(to)
  }
  return (
    <input
      ref={ref}
      className={className + ' ep-edit'}
      value={text}
      placeholder={placeholder}
      aria-label={label}
      autoComplete="off"
      maxLength={required ? 80 : 200}
      onChange={(e) => setText(e.target.value)}
      onKeyDown={(e) => {
        if (e.key === 'Enter') finish(true)
        else if (e.key === 'Escape') {
          e.stopPropagation()
          finish(false)
        }
      }}
      onBlur={() => finish(!!text.trim() || !required)}
    />
  )
}

/** "2 of 4 done" with a thin bar, for the tab row of an epic page. */
export function EpicProgress({ issues, className }: { issues: Issue[]; className?: string }) {
  const { done, total, share } = epicProgress(issues)
  if (!total) return null
  return (
    <div className={'epic-prog' + (className ? ' ' + className : '')} aria-label={`${done} of ${total} done`}>
      <span>
        {done} of {total} done
      </span>
      <span className="bar" role="presentation">
        <i style={{ width: `${Math.round(share * 100)}%` }} />
      </span>
    </div>
  )
}

/** The name of an epic page is its active tab: renaming turns that tab into an input. */
export function EpicTabRename({ epic }: { epic: Epic }) {
  return <InlineInput value={epic.name} placeholder="Epic name" label="Name" className="ptab-edit" required onSave={(to) => void renameEpic(epic.id, to)} />
}

/** Whether the name of this epic is being edited in its tab. */
export const useRenamingTab = (epicId: string | undefined) => useEpicUi((s) => !!epicId && s.editing?.id === epicId && s.editing.field === 'name')

/** The description under the tabs of an epic page. Without one it takes no room; the `…` menu adds it. */
export function EpicHeader({ epic, issues }: { epic: Epic; issues: Issue[] }) {
  const editing = useEpicUi((s) => (s.editing?.id === epic.id && s.editing.field === 'description' ? true : false))
  const bare = !epic.description && !editing
  return (
    <div className={'epic-head' + (bare && !epic.archived ? ' bare' : '')}>
      {epic.archived && (
        <div className="epic-archived">
          Archived <span aria-hidden="true">·</span>{' '}
          <button type="button" className="link-btn" onClick={() => toggleEpicArchived(epic.id)}>
            Unarchive
          </button>
        </div>
      )}
      <InlineText className="epic-desc" value={epic.description} placeholder="Add a description…" label="Description" editing={editing} onEdit={() => editEpicField(epic.id, 'description')} onSave={(to) => void describeEpic(epic.id, to)} />
      <EpicProgress issues={issues} className="phone-only" />
    </div>
  )
}

/** The name of a sidebar epic row becomes an input. */
export function EpicRenameRow({ epic }: { epic: Epic }) {
  const input = useRef<HTMLInputElement>(null)
  const done = useRef(false)
  useEffect(() => {
    input.current?.focus()
    input.current?.select()
  }, [])
  const finish = (save: boolean) => {
    if (done.current) return
    done.current = true
    renameEpicRow(null)
    const to = input.current?.value.trim() ?? ''
    if (save && to && to !== epic.name) void renameEpic(epic.id, to)
  }
  return (
    <div className="nav-item sub renaming">
      <Icon name="layers" size="sm" />
      <input
        ref={input}
        className="rename-in"
        defaultValue={epic.name}
        aria-label="Epic name"
        autoComplete="off"
        onKeyDown={(e) => {
          if (e.key === 'Enter') finish(true)
          else if (e.key === 'Escape') finish(false)
        }}
        onBlur={() => finish(false)}
      />
    </div>
  )
}
