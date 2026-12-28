import { useEffect, useRef } from 'react'
import { Link, Navigate, useLocation, useParams } from 'react-router'
import { useUploads } from '../replica/fileActions'
import { startReplica, stopReplica } from '../replica/store'
import { AuthFrame } from '../screens/Login'
import { sessionLost, useSession } from '../session'
import { dismissButtons } from '../ui/toast'
import { ToastView } from '../ui/toast-view'
import { useUi } from '../ui/state'
import { useReply } from '../views/replyTarget'
import { lastDeleted, restoreDeleted } from './deletedWorkspace'
import { Frame } from './Frame'
import { keepView } from './latestView'
import { isAt, outside, pathIn, redirectTo } from './routes'
import { EmptyPanels, Shell } from './Shell'
import { useWaitingFeed } from './waiting'
import { NewWorkspaceDialog } from './WorkspaceDialogs'
import { closeWorkspace, lastWorkspace, openWorkspace, slugNow, useWorkspaces } from './workspaces'
import { dismissCloseAsk } from '../replica/linkActions'
import { dismissWaitingAsk } from '../replica/waiting'
import { useEpicUi } from './epics'

/** The messages are drawn here, over every workspace, so that they stay mounted from one to the next. */
export function WorkspaceGate() {
  return (
    <>
      <OpenWorkspace />
      <ToastView />
    </>
  )
}

/** Opens the workspace that the address names. An address without one, or with an old slug, goes where it leads now. */
function OpenWorkspace() {
  const { list, open } = useWorkspaces()
  const me = useSession((s) => s.member!.id)
  const { workspace: slug = '' } = useParams()
  const { pathname, search, hash } = useLocation()
  const mine = list.map((w) => w.slug)
  const to = redirectTo(pathname, mine, lastWorkspace()) ?? renamed(slug, pathname)
  const target = to ? undefined : list.find((w) => w.slug === slug)
  const id = target?.id
  useWaitingFeed()

  useEffect(() => {
    if (!id) return
    openWorkspace(useWorkspaces.getState().list.find((w) => w.id === id)!)
    void startReplica(me, id, sessionLost)
    return leave
  }, [id, me])

  useEffect(() => {
    if (id) keepView(id, pathname)
  }, [id, pathname])

  // `/connect` also shows the connect sheet, in the workspace it led to. It is asked for once and kept nowhere, so
  // that neither a reload nor Back opens it again.
  const connecting = !!to && isAt(outside.connect, pathname)
  const connectAsked = useRef(false)
  useEffect(() => {
    if (connecting) connectAsked.current = true
    else if (connectAsked.current && id && open === id) {
      connectAsked.current = false
      useUi.getState().setConnect(true)
    }
  }, [connecting, id, open])

  if (to) return <Navigate to={to + search + hash} replace />
  if (!target) return <NoWorkspace slug={slug} />
  return <Frame workspace={target}>{open === id ? <Shell key={id} /> : <EmptyPanels />}</Frame>
}

/** The same address with the slug its workspace has now. */
function renamed(slug: string, pathname: string): string | null {
  const now = slugNow(slug)
  return now === slug ? null : `/${now}${pathname.slice(slug.length + 1)}`
}

/** Nothing of a workspace may reach the next one: an Undo would act on it, and issue keys repeat. */
export function leave() {
  dismissButtons()
  useReply.getState().cancel()
  useUploads.setState({ items: [], held: {}, pending: {} })
  useUi.setState({ connect: false, invite: false, renaming: null, flash: null, newWorkspace: false, transfer: null })
  // A prompt or popover that holds a write names an issue by key, which the next workspace may use too.
  dismissCloseAsk()
  dismissWaitingAsk()
  useEpicUi.setState({ creating: null, deleting: null, editing: null })
  stopReplica()
  closeWorkspace()
}

/** The address names no workspace of mine: a wrong one, or one that I left or that is gone. */
function NoWorkspace({ slug }: { slug: string }) {
  const { list } = useWorkspaces()
  const home = list.find((w) => w.slug === lastWorkspace()) ?? list[0]
  if (!home) {
    const deleted = lastDeleted()
    return (
      <>
        <AuthFrame title="You are in no workspace">
          <p className="auth-text">Create one, or ask someone for an invite link.</p>
          <button className="btn primary lg" onClick={() => useUi.getState().setNewWorkspace(true)}>
            Create a workspace
          </button>
          {deleted && (
            <button className="btn lg" onClick={() => void restoreDeleted(deleted)}>
              Restore {deleted.name}
            </button>
          )}
          <button className="btn lg" onClick={() => void useSession.getState().logout()}>
            Sign out
          </button>
        </AuthFrame>
        <NewWorkspaceDialog />
      </>
    )
  }
  return (
    <AuthFrame title="Nothing here">
      <p className="auth-text">There is no workspace “{slug}”, or you are not in it.</p>
      <Link className="btn primary lg" to={pathIn(home.slug).decisions()}>
        Open {home.name}
      </Link>
    </AuthFrame>
  )
}
