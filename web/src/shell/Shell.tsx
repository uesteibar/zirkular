import { useEffect, type CSSProperties, type ReactNode } from 'react'
import { Outlet, useLocation } from 'react-router'
import { SERVER_UNREACHABLE } from '../api'
import { useReplica } from '../replica/store'
import { Unreachable } from '../screens/Unreachable'
import { ContextMenuHost } from '../ctxmenu/ContextMenu'
import { closeDuePicker, DuePickerHost } from '../ui/DueDatePicker'
import { closeRepeat, RepeatPickerHost } from '../ui/RepeatPicker'
import { installLayers } from '../ui/layers'
import { closeMenu, MenuHost } from '../ui/menu'
import { RestoredPage } from './RestoredPage'
import { useUi } from '../ui/state'
import { DeleteEpicHost, NewEpicHost } from './EpicUi'
import { ChangeServerButton } from './ChangeServerButton'
import { ConnectSheet } from './ConnectSheet'
import { InviteDialog } from './InviteDialog'
import { IconPickerHost } from './IconPicker'
import { useDragAndDrop } from '../views/board/drag'
import { useGlobalKeys } from './keys'
import { NewIssue } from './NewIssue'
import { DeleteProjectDialog, NewProjectDialog } from './ProjectDialogs'
import { Palette } from './Palette'
import { offerRestore } from './deletedWorkspace'
import { TransferHost } from './TransferDialog'
import { UpdateCardHost } from './UpdateNotice'
import { closeUpdate } from './useUpdate'
import { MoveHost } from './MoveDialog'
import { NewWorkspaceDialog } from './WorkspaceDialogs'
import { Sidebar, Tabbar } from './Sidebar'
import { CloseHost } from '../views/issue/CloseConfirm'
import { WaitingHost } from '../views/issue/WaitingPrompt'
import { useInboxFeed } from '../views/inbox/store'
import { SIDEBAR_RAIL_WIDTH } from './sidebarWidth'

/** The place of the sidebar and the white panel beside it. */
function Panels({ children }: { children: ReactNode }) {
  const rail = useUi((s) => s.sideRail)
  const sideWidth = useUi((s) => s.sideWidth)
  const dragging = useUi((s) => s.sideDragging)
  const snapping = useUi((s) => s.sideSnapping)
  return (
    <div
      className={'app' + (rail ? ' rail' : '') + (dragging ? ' side-dragging' : '') + (snapping ? ' side-snapping' : '')}
      style={{ '--side-w': `${rail ? SIDEBAR_RAIL_WIDTH : sideWidth}px` } as CSSProperties}
    >
      {children}
    </div>
  )
}

/** While a workspace loads, the panel holds its place: a switch changes what is in it, not the window. */
export function EmptyPanels() {
  return (
    <Panels>
      <main className="main" />
    </Panels>
  )
}

/** What is inside a workspace: sidebar, the page, the tab bar on a phone, and the overlays. */
export function Shell() {
  const phase = useReplica((s) => s.phase)
  const palette = useUi((s) => s.palette)
  const connect = useUi((s) => s.connect)
  const { pathname } = useLocation()
  useGlobalKeys()
  useDragAndDrop()
  useInboxFeed()

  useEffect(() => installLayers(), [])

  // Opening another page closes whatever floated over the last one.
  useEffect(() => {
    useUi.getState().setPalette(false)
    useUi.getState().closeNewIssue()
    useUi.getState().setNewProject(false)
    useUi.getState().setConfirmDelete(null)
    useUi.getState().setNewWorkspace(false)
    useUi.getState().setTransfer(null)
    useUi.getState().setMoving(null)
    closeMenu()
    closeDuePicker()
    closeRepeat()
    closeUpdate()
  }, [pathname])

  // The page of a deleted workspace is gone with it, so the one that opens next offers the Undo.
  useEffect(() => {
    if (phase === 'ready') offerRestore()
  }, [phase])

  if (phase === 'failed') return <Failed />
  if (phase !== 'ready') return <EmptyPanels />
  return (
    <>
      <Panels>
        <Sidebar />
        <main className="main" id="main">
          <RestoredPage>
            <Outlet />
          </RestoredPage>
        </main>
        <Tabbar />
      </Panels>
      {palette && <Palette />}
      {connect && <ConnectSheet />}
      <InviteDialog />
      <IconPickerHost />
      <NewIssue />
      <NewProjectDialog />
      <DeleteProjectDialog />
      <NewWorkspaceDialog />
      <TransferHost />
      <MoveHost />
      <NewEpicHost />
      <DeleteEpicHost />
      <CloseHost />
      <WaitingHost />
      <MenuHost />
      <UpdateCardHost />
      <DuePickerHost />
      <RepeatPickerHost />
      <ContextMenuHost />
    </>
  )
}

function Failed() {
  const error = useReplica((s) => s.error)
  if (error === SERVER_UNREACHABLE) return <Unreachable />
  return (
    <main className="auth">
      <section className="auth-card">
        <h1>Cannot load your workspace</h1>
        <p className="auth-error" role="alert">
          {error ?? 'The server did not answer.'}
        </p>
        <button className="btn primary lg" onClick={() => window.location.reload()}>
          Try again
        </button>
        <ChangeServerButton />
      </section>
    </main>
  )
}
