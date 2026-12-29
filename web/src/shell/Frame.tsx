import { useMemo, useState, type ReactNode } from 'react'
import { SERVER_UNREACHABLE, type Workspace } from '../api'
import { inDesktopApp } from '../push/desktop'
import { useReplica } from '../replica/store'
import { Icon } from '../ui/icons'
import { MenuHost } from '../ui/menu'
import { usePhone, useUi } from '../ui/state'
import { Tooltips } from '../ui/tooltip'
import { onMac, windowHandle } from './appWindow'
import { BarSlotsContext } from './barSlots'
import { BarWorkspaces } from './BarWorkspaces'
import { HistoryButtons } from './HistoryButtons'
import { OfflineSign } from './OfflineSign'
import { useIsPicture } from './setup/useSetUp'
import { useSidebarPlace } from './useSidebarPlace'
import { inBar, useWorkspaces } from './workspaces'

/**
 * What stays on screen while the workspace inside it changes: the bar across the top, with my workspaces in it. The
 * page inside puts its title there. A workspace that cannot load shows only that. One that is only out of reach keeps
 * the workspaces, the way back to one that is kept here. A phone has no bar.
 */
export function Frame({ workspace, children }: { workspace: Workspace; children: ReactNode }) {
  const failed = useReplica((s) => s.phase === 'failed')
  const outOfReach = useReplica((s) => s.error === SERVER_UNREACHABLE)
  const many = useWorkspaces((s) => inBar(s.list))
  const phone = usePhone()
  const [title, setTitle] = useState<HTMLElement | null>(null)
  const [actions, setActions] = useState<HTMLElement | null>(null)
  const slots = useMemo(() => (phone ? null : { title, actions }), [phone, title, actions])
  const hasBar = !failed || (outOfReach && many)
  return (
    <div className={'frame' + (many ? ' many-ws' : '')}>
      {hasBar && (
        <Bar workspaces={many && <BarWorkspaces here={workspace.id} reachable={!failed} />}>
          {!failed && <PagePart name={workspace.name} titleRef={setTitle} actionsRef={setActions} />}
        </Bar>
      )}
      <BarSlotsContext value={slots}>{children}</BarSlotsContext>
      <MenuHost />
      <Tooltips />
    </div>
  )
}

/**
 * The top of a page that has no bar: it keeps the page clear of the Mac's window buttons, and moves the window.
 * It is there from the first frame, so also before anyone is known to be signed in.
 */
export function WindowStrip() {
  return <div className="win-strip" {...windowHandle} />
}

/** `children` is what belongs to the workspace on screen: without it there is no sidebar to fold and nowhere to go back to. */
function Bar({ workspaces, children }: { workspaces: ReactNode; children: ReactNode }) {
  const { state, style } = useSidebarPlace()
  // Of the bar, the workspaces are still there for the person, and the window.
  const picture = useIsPicture()
  return (
    <header className={'bar' + state} style={style} {...windowHandle}>
      <div className="bar-lead">
        {children && <FoldButton inert={picture} />}
        {children && !picture && inDesktopApp() && <HistoryButtons />}
        {workspaces}
      </div>
      {children && (
        <div className="bar-page" inert={picture}>
          {children}
        </div>
      )}
    </header>
  )
}

function FoldButton({ inert }: { inert: boolean }) {
  const rail = useUi((s) => s.sideRail)
  const fold = rail ? 'Expand sidebar' : 'Collapse sidebar'
  return (
    <button className="b-btn" inert={inert} aria-label={fold} aria-expanded={!rail} data-tip={fold} data-tip-key="[" onClick={useUi.getState().toggleSideRail}>
      <Icon name="panel-left" />
    </button>
  )
}

type Slot = (el: HTMLElement | null) => void

/** The page's title, the search and the page's buttons. The place of "Offline" is always kept, so nothing moves for it. */
function PagePart({ name, titleRef, actionsRef }: { name: string; titleRef: Slot; actionsRef: Slot }) {
  return (
    <>
      <div className="bar-title" ref={titleRef} />
      <div className="bar-offline">
        <OfflineSign at="bar" />
      </div>
      <button className="find" aria-haspopup="dialog" onClick={() => useUi.getState().setPalette(true)}>
        <Icon name="search" size="sm" />
        <span>Search {name}</span>
        <kbd aria-hidden>{onMac() ? '⌘K' : 'Ctrl+K'}</kbd>
      </button>
      <div className="bar-acts" ref={actionsRef} />
    </>
  )
}
