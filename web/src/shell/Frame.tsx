import type { ReactNode } from 'react'
import { SERVER_UNREACHABLE, type Workspace } from '../api'
import { inDesktopApp } from '../push/desktop'
import { useReplica } from '../replica/store'
import { Icon } from '../ui/icons'
import { useUi } from '../ui/state'
import { Tooltips } from '../ui/tooltip'
import { onMac, windowHandle } from './appWindow'
import { HistoryButtons } from './HistoryButtons'
import { OfflineSign } from './OfflineSign'
import { WorkspaceColumn } from './WorkspaceColumn'
import { inColumn, useWorkspaces } from './workspaces'

/**
 * What stays on screen while the workspace inside it changes: the bar across the top and the column of workspaces.
 * A workspace that cannot load shows only that. One that is only out of reach keeps the column, the way back to
 * a workspace that is kept here. On a phone neither of them shows.
 */
export function Frame({ workspace, children }: { workspace: Workspace; children: ReactNode }) {
  const failed = useReplica((s) => s.phase === 'failed')
  const outOfReach = useReplica((s) => s.error === SERVER_UNREACHABLE)
  const column = useWorkspaces((s) => inColumn(s.list)) && (!failed || outOfReach)
  return (
    <div className={'frame' + (column ? ' with-column' : '')}>
      {!failed && <Bar name={workspace.name} />}
      {column && <WorkspaceColumn here={workspace.id} />}
      {children}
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

function Bar({ name }: { name: string }) {
  const rail = useUi((s) => s.sideRail)
  const fold = rail ? 'Expand sidebar' : 'Collapse sidebar'
  const app = inDesktopApp()
  return (
    <header className={'bar' + (app ? ' has-history' : '')} {...windowHandle}>
      <button className="b-btn" aria-label={fold} aria-expanded={!rail} data-tip={fold} data-tip-key="[" onClick={useUi.getState().toggleSideRail}>
        <Icon name="panel-left" />
      </button>
      {app && <HistoryButtons />}
      <button className="find" aria-haspopup="dialog" onClick={() => useUi.getState().setPalette(true)}>
        <Icon name="search" size="sm" />
        <span>Search {name}</span>
        <kbd aria-hidden>{onMac() ? '⌘K' : 'Ctrl+K'}</kbd>
      </button>
      <OfflineSign at="bar" />
    </header>
  )
}
