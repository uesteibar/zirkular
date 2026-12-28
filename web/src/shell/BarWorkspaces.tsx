import type { Workspace } from '../api'
import { useElsewhere } from './waiting'
import { WorkspaceChip } from './WorkspaceChip'
import { placeKeys } from './workspaceKeys'
import { openHidden, openSwitcher, switchTo } from './WorkspaceSwitcher'
import { shownInBar, useWorkspaces } from './workspaces'

/**
 * My workspaces in the bar, and a button for the ones it has no room for. `here` is the one that the address names: the
 * ring is on it before it has loaded. It has no menu while it is out of reach.
 */
export function BarWorkspaces({ here, reachable }: { here: string; reachable: boolean }) {
  const list = useWorkspaces((s) => s.list)
  const elsewhere = useElsewhere()
  const news = (w: Workspace) => (w.id === here ? 0 : (elsewhere.find((n) => n.workspace.id === w.id)?.count ?? 0))
  const shown = shownInBar(list, here)
  const hidden = list.filter((w) => !shown.includes(w))
  return (
    <nav className="bar-ws" aria-label="Workspaces">
      {shown.map((w) => (
        <Square key={w.id} workspace={w} keys={placeKeys(list.indexOf(w))} news={news(w)} open={w.id === here} hasMenu={reachable} />
      ))}
      {hidden.length > 0 && <More count={hidden.length} news={hidden.reduce((sum, w) => sum + news(w), 0)} here={here} />}
    </nav>
  )
}

const freshOf = (news: number) => (news ? `${news} new` : undefined)

const Dot = ({ on }: { on: boolean }) => <i className={'w-dot' + (on ? ' show' : '')} />

type SquareProps = { workspace: Workspace; keys?: string; news: number; open: boolean; hasMenu: boolean }

function Square({ workspace, keys, news, open, hasMenu }: SquareProps) {
  const fresh = freshOf(news)
  const press = (button: Element) => {
    if (!open) switchTo(workspace)
    else if (hasMenu) openSwitcher(button)
  }
  return (
    <button
      className="w-btn"
      aria-current={open || undefined}
      aria-haspopup={open && hasMenu ? 'menu' : undefined}
      aria-label={fresh ? `${workspace.name}, ${fresh}` : workspace.name}
      data-tip={workspace.name}
      data-tip-key={keys}
      data-tip-note={fresh}
      onClick={(e) => press(e.currentTarget)}
    >
      <WorkspaceChip workspace={workspace} />
      <Dot on={!!fresh} />
    </button>
  )
}

function More({ count, news, here }: { count: number; news: number; here: string }) {
  const fresh = freshOf(news)
  const name = `${count} more ${count === 1 ? 'workspace' : 'workspaces'}`
  return (
    <button
      className="w-more"
      aria-haspopup="menu"
      aria-label={fresh ? `${name}, ${fresh}` : name}
      data-tip={name}
      data-tip-note={fresh}
      onClick={(e) => openHidden(e.currentTarget, here)}
    >
      +{count}
      <Dot on={!!fresh} />
    </button>
  )
}
