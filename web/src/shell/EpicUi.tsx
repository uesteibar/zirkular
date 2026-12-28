import { useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent } from 'react'
import { createPortal } from 'react-dom'
import { useNavigate } from 'react-router'
import { useReplica } from '../replica/store'
import type { Epic, Issue } from '../replica/types'
import { epicAt, path } from './routes'
import { Icon } from '../ui/icons'
import { openMenu } from '../ui/menu'
import { boundsFor, popoverLeft } from '../ui/place'
import { isMobile } from '../ui/state'
import { showToast, showUndo } from '../ui/toast'
import { deleteEpic, renameEpic, setEpicArchived } from '../replica/actions'
import { epicProgress } from '../replica/select'
import { workspaceLeft } from './workspace'
import { EpicDescription, EpicDescriptionEditor } from './EpicDescription'
import {
  askDeleteEpic,
  closeDeleteEpic,
  closeNewEpic,
  createEpicFor,
  descriptionRefusal,
  editEpicField,
  epicIssueCount,
  stopEditingEpic,
  useEpicUi,
} from './epics'
import { sendAs, type SentAs } from '../views/unsent'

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

/** The `…` menu of an epic, on its page in the top bar. */
export function openEpicMenu(id: string, anchor: Element) {
  const epic = useReplica.getState().view.epics[id]
  if (!epic) return
  openMenu(anchor, {
    sig: `epic-${id}`,
    kind: 'pick',
    title: epic.name,
    search: false,
    items: [
      { id: RENAME, label: 'Rename', lead: <Icon name="pencil" size="sm" /> },
      { id: EDIT_DESCRIPTION, label: 'Edit description', lead: <Icon name="align-left" size="sm" /> },
      epic.archived
        ? { id: ARCHIVE, label: 'Unarchive epic', lead: <Icon name="archive-restore" size="sm" /> }
        : { id: ARCHIVE, label: 'Archive epic', lead: <Icon name="archive" size="sm" /> },
      { id: DELETE, label: 'Delete epic…', lead: <Icon name="trash-2" size="sm" /> },
    ],
    selected: () => [],
    onPick: (item) => {
      if (item === RENAME) editEpicField(id, 'name')
      else if (item === EDIT_DESCRIPTION) editEpicField(id, 'description')
      else if (item === ARCHIVE) toggleEpicArchived(id)
      else askDeleteEpic(id)
    },
  })
}

/** Archive or unarchive at once; the toast's Undo sends the opposite write. */
export function toggleEpicArchived(id: string) {
  const archived = !useReplica.getState().view.epics[id]?.archived
  const pending = setEpicArchived(id, archived)
  if (pending) showUndo(archived ? 'Epic archived' : 'Epic unarchived', archived ? 'archive' : 'archive-restore', pending)
}

/** Where the new epic goes: popover on a desktop, bottom sheet on a phone. */
export function NewEpicHost() {
  const req = useEpicUi((s) => s.creating)
  return req ? <NewEpic key={req.projectId + (req.assignKey ?? '')} req={req} /> : null
}

/** Under what it hangs from, and out of sight until that is measured. A sheet has its own place. */
function usePopoverPlace(anchor: Element | null, sheet: boolean) {
  const [pos, setPos] = useState({ left: -9999, top: -9999 })
  useLayoutEffect(() => {
    if (sheet || !anchor) return
    const r = anchor.getBoundingClientRect()
    setPos({ left: popoverLeft(r, POPOVER_WIDTH, boundsFor(r)), top: r.bottom + 6 })
  }, [anchor, sheet])
  return sheet ? undefined : pos
}

function NewEpic({ req }: { req: NonNullable<ReturnType<typeof useEpicUi.getState>['creating']> }) {
  const navigate = useNavigate()
  const project = useReplica((s) => s.view.projects[req.projectId])
  const [name, setName] = useState('')
  const [description, setDescription] = useState('')
  const ref = useRef<HTMLDivElement>(null)
  const nameIn = useRef<HTMLInputElement>(null)
  const sheet = isMobile()
  const [busy, setBusy] = useState(false)
  const ready = !!name.trim() && !busy
  /** What the create went out as, so that a second try of the same writes nothing (law 40). */
  const sent = useRef<SentAs>(undefined)

  const place = usePopoverPlace(req.anchor, sheet)
  useEffect(() => nameIn.current?.focus({ preventScroll: true }), [])
  useEffect(() => {
    if (sheet) return
    const onDown = (e: PointerEvent) => {
      if (!ref.current?.contains(e.target as Node) && !(e.target as Element).closest('.menu, .tbl-tools')) closeNewEpic()
    }
    document.addEventListener('pointerdown', onDown, true)
    return () => document.removeEventListener('pointerdown', onDown, true)
  }, [sheet])

  const create = async () => {
    if (!ready || busy) return
    const refusal = descriptionRefusal(description)
    if (refusal) return void showToast(refusal, 'x')
    setBusy(true)
    const left = workspaceLeft()
    sent.current = sendAs(sent.current, JSON.stringify([req.projectId, name.trim(), description.trim()]))
    const id = await createEpicFor(req.projectId, name, description, req.assignKey, sent.current.key)
    // Left meanwhile: the dialog went with its workspace, and one open now is the other's.
    if (left()) return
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
    <div ref={ref} className={sheet ? 'modal modal-sm dialog-sheet' : 'epic-pop'} role="dialog" aria-modal={sheet || undefined} aria-label="New epic" style={place} onKeyDown={onEscape(closeNewEpic)}>
      <div className="modal-h">New epic{project ? <span className="ep-in-project"> in {project.name}</span> : null}</div>
      <input ref={nameIn} className="title-in" value={name} onChange={(e) => setName(e.target.value)} onKeyDown={onEnter} placeholder="Epic name" aria-label="Name" autoComplete="off" maxLength={80} />
      <EpicDescriptionEditor content="" placeholder="Description (optional)" className="ep-desc-in" onChange={setDescription} onSubmit={() => void create()} />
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
  const here = epicAt(window.location.pathname) === epic.id
  closeDeleteEpic()
  const pending = deleteEpic(epic.id)
  if (!pending) return
  if (here) void navigate(path.project(epic.project_id))
  showUndo('Epic deleted', 'trash-2', pending)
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

/** The name as an input in place. Enter or leaving saves, Escape puts it back, and an empty one is not saved. */
function NameInput({ value, onSave }: { value: string; onSave: (to: string) => void }) {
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
    if (save && !to) return
    settled.current = true
    stopEditingEpic()
    if (save && to !== value) onSave(to)
  }
  return (
    <input
      ref={ref}
      className="ptab-edit ep-edit"
      value={text}
      placeholder="Epic name"
      aria-label="Name"
      autoComplete="off"
      maxLength={80}
      onChange={(e) => setText(e.target.value)}
      onKeyDown={(e) => {
        if (e.key === 'Enter') finish(true)
        else if (e.key === 'Escape') {
          e.stopPropagation()
          finish(false)
        }
      }}
      onBlur={() => finish(!!text.trim())}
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
  return <NameInput value={epic.name} onSave={(to) => void renameEpic(epic.id, to)} />
}

/** Whether the name of this epic is being edited in its tab. */
export const useRenamingTab = (epicId: string | undefined) => useEpicUi((s) => !!epicId && s.editing?.id === epicId && s.editing.field === 'name')

/** The description under the tabs of an epic page. Without one it takes no room; the `…` menu adds it. */
export function EpicHeader({ epic, issues }: { epic: Epic; issues: Issue[] }) {
  const editing = useEpicUi((s) => s.editing?.id === epic.id && s.editing.field === 'description')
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
      <EpicDescription epic={epic} />
      <EpicProgress issues={issues} className="phone-only" />
    </div>
  )
}
