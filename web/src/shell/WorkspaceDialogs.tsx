import { useEffect, useRef, useState, type ReactNode } from 'react'
import { api, type Workspace } from '../api'
import { removeMember } from '../replica/actions'
import { useReplica } from '../replica/store'
import type { Member } from '../replica/types'
import { useSession } from '../session'
import { useUi } from '../ui/state'
import { showToast } from '../ui/toast'
import { useEscape } from '../ui/useEscape'
import { rememberDeleted } from './deletedWorkspace'
import { goToWorkspace } from './latestView'
import { goTo } from './navigator'
import { pathIn } from './routes'
import { cleanSlug, slugProblem, SLUG_MAX, suggestSlug } from './workspaceSlug'
import { dropWorkspace, putWorkspace, useWorkspaces } from './workspaces'

const messageOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback)

export function NewWorkspaceDialog() {
  const open = useUi((s) => s.newWorkspace)
  return open ? <NewWorkspace /> : null
}

function NewWorkspace() {
  const [name, setName] = useState('')
  // Until the address is typed by hand it follows the name.
  const [typed, setTyped] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [refusal, setRefusal] = useState<string | null>(null)
  const nameIn = useRef<HTMLInputElement>(null)
  const slug = typed ?? suggestSlug(name)
  const problem = slug ? slugProblem(slug) : null
  const ready = !!name.trim() && !!slug && !problem

  useEffect(() => nameIn.current?.focus(), [])
  const close = () => useUi.getState().setNewWorkspace(false)
  useEscape(close)

  const create = async () => {
    if (!ready || busy) return
    setBusy(true)
    try {
      const { workspace } = await api.createWorkspace({ name: name.trim(), slug })
      close()
      putWorkspace(workspace)
      goTo(pathIn(workspace.slug).projects)
      showToast(`${workspace.name} created`)
    } catch (e) {
      setRefusal(messageOf(e, 'Could not create the workspace'))
      setBusy(false)
    }
  }
  const onEnter = (e: React.KeyboardEvent) => {
    if (e.key !== 'Enter') return
    e.preventDefault()
    void create()
  }

  return (
    <>
      <div className="scrim" onClick={close} />
      <div className="modal modal-sm" role="dialog" aria-modal="true" aria-label="Create a workspace">
        <div className="modal-h">
          <span>Create a workspace</span>
        </div>
        <input
          className="title-in"
          ref={nameIn}
          value={name}
          onChange={(e) => {
            setName(e.target.value)
            setRefusal(null)
          }}
          onKeyDown={onEnter}
          placeholder="Workspace name"
          aria-label="Name"
          autoComplete="off"
        />
        <label className="key-row">
          <span>Address</span>
          <SlugField
            value={slug}
            onChange={(v) => {
              setTyped(v)
              setRefusal(null)
            }}
            onKeyDown={onEnter}
          />
          <span className="key-note" role={refusal || problem ? 'alert' : undefined}>
            {refusal ?? problem ?? 'It has its own projects, labels and members. You can change the address later.'}
          </span>
        </label>
        <div className="modal-f">
          <span style={{ flex: 1 }} />
          <button className="btn" onClick={close}>
            Cancel
          </button>
          <button className="btn primary" disabled={!ready || busy} onClick={() => void create()}>
            Create workspace <kbd className="key-hint">↵</kbd>
          </button>
        </div>
      </div>
    </>
  )
}

type SlugFieldProps = { value: string; onChange: (slug: string) => void; onKeyDown?: (e: React.KeyboardEvent) => void }

/** A workspace's address: this site, and the slug after it. */
export function SlugField({ value, onChange, onKeyDown }: SlugFieldProps) {
  return (
    <span className="slug-f">
      <span className="slug-host">{window.location.host}/</span>
      <input
        aria-label="Address"
        value={value}
        onChange={(e) => onChange(cleanSlug(e.target.value))}
        onKeyDown={onKeyDown}
        maxLength={SLUG_MAX}
        autoComplete="off"
        autoCapitalize="none"
        spellCheck={false}
      />
    </span>
  )
}

type ConfirmProps = { title: string; children: ReactNode; action: string; /** Nothing is lost for good, so the button is not red. */ mild?: boolean; problem?: string | null; busy?: boolean; onClose: () => void; onConfirm: () => void }

/** Asks before something that takes work away or somewhere else. The server's refusal stays in it, for the person to act on. */
export function ConfirmDialog({ title, children, action, mild, problem, busy, onClose, onConfirm }: ConfirmProps) {
  useEscape(onClose)
  return (
    <>
      <div className="scrim" onClick={onClose} />
      <div className="modal modal-sm dialog-sheet" role="alertdialog" aria-modal="true" aria-label={title}>
        <div className="confirm-body">
          <h3>{title}</h3>
          {children}
          {problem && (
            <p className="confirm-problem" role="alert">
              {problem}
            </p>
          )}
        </div>
        <div className="modal-f">
          <span style={{ flex: 1 }} />
          <button className="btn" onClick={onClose} autoFocus>
            Cancel
          </button>
          <button className={'btn ' + (mild ? 'primary' : 'danger')} disabled={busy} onClick={onConfirm}>
            {action}
          </button>
        </div>
      </div>
    </>
  )
}

/** Away from a workspace of mine that is no longer one: to the first of the others, or the page that says there is none. */
function goWithout(id: string) {
  const next = useWorkspaces.getState().list.find((w) => w.id !== id)
  if (next) goToWorkspace(next, pathIn(next.slug).my)
  else goTo('/')
}

/** Leave the page of a workspace, then the workspace: the other way round, the page would say that it is not there. */
export function leaveFor({ id, slug }: Workspace) {
  goWithout(id)
  dropWorkspace(slug)
}

export function DeleteWorkspaceDialog({ workspace, onClose }: { workspace: Workspace; onClose: () => void }) {
  const [problem, setProblem] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const others = useReplica((s) => Object.values(s.view.members).filter((m) => !m.revoked_at).length - 1)

  const remove = async () => {
    setBusy(true)
    try {
      await api.deleteWorkspace(workspace.slug)
      rememberDeleted(workspace)
      leaveFor(workspace)
    } catch (e) {
      setProblem(messageOf(e, 'Could not delete the workspace'))
      setBusy(false)
    }
  }

  return (
    <ConfirmDialog title={`Delete ${workspace.name}?`} action="Delete workspace" problem={problem} busy={busy} onClose={onClose} onConfirm={() => void remove()}>
      <p>
        {others > 0 ? `You and ${others} ${others === 1 ? 'other member' : 'others'} lose it at once` : 'You lose it at once'}, with the personal projects in it. You can undo it for ten
        minutes.
      </p>
    </ConfirmDialog>
  )
}

/** Takes a member out of the workspace on screen, or me: then this page is over too. */
export function RemoveMemberDialog({ workspace, member, onClose, onRemoved }: { workspace: Workspace; member: Member; onClose: () => void; onRemoved?: () => void }) {
  const [problem, setProblem] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const mine = useSession((s) => s.member!.id) === member.id

  const leave = async () => {
    setBusy(true)
    try {
      await api.removeFromWorkspace(workspace.slug, member.id)
      leaveFor(workspace)
      showToast(`You left ${workspace.name}`)
    } catch (e) {
      setProblem(messageOf(e, 'Could not leave the workspace'))
      setBusy(false)
    }
  }
  const remove = () => {
    void removeMember(member.id)
    onClose()
    onRemoved?.()
  }

  if (mine) {
    return (
      <ConfirmDialog title={`Leave ${workspace.name}?`} action="Leave workspace" problem={problem} busy={busy} onClose={onClose} onConfirm={() => void leave()}>
        <p>Issues assigned to you here are unassigned, and questions waiting for you are withdrawn. Your comments and history stay. To come back you need a new invite.</p>
      </ConfirmDialog>
    )
  }
  return (
    <ConfirmDialog title={`Remove ${member.name} from ${workspace.name}?`} action={`Remove ${member.short}`} onClose={onClose} onConfirm={remove}>
      <p>
        Issues assigned to {member.short} here are unassigned{member.kind === 'agent' ? `, and open questions from ${member.short} are withdrawn` : `, and questions waiting for ${member.short} are withdrawn`}. Comments and history stay. To come back, {member.short} needs a new{' '}
        {member.kind === 'agent' ? 'connect code' : 'invite'}.
      </p>
    </ConfirmDialog>
  )
}
