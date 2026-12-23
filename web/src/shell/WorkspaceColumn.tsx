import { Icon } from '../ui/icons'
import { useUi } from '../ui/state'
import { useElsewhere } from './waiting'
import { WorkspaceChip } from './WorkspaceChip'
import { placeKeys } from './workspaceKeys'
import { openSwitcher, switchTo } from './WorkspaceSwitcher'
import { useWorkspaces } from './workspaces'

const CREATE = 'Create a workspace'

/** My workspaces down the left edge. `here` is the one that the address names: the ring is on it before it has loaded. */
export function WorkspaceColumn({ here }: { here: string }) {
  const list = useWorkspaces((s) => s.list)
  const news = useElsewhere()
  return (
    <nav className="wsrail" aria-label="Workspaces">
      {list.map((w, place) => {
        const on = w.id === here
        const count = on ? 0 : (news.find((n) => n.workspace.id === w.id)?.count ?? 0)
        const fresh = count ? `${count} new` : undefined
        return (
          <button
            key={w.id}
            className="w-btn"
            aria-current={on || undefined}
            aria-haspopup={on ? 'menu' : undefined}
            aria-label={fresh ? `${w.name}, ${fresh}` : w.name}
            data-tip={w.name}
            data-tip-key={placeKeys(place)}
            data-tip-note={fresh}
            data-tip-side="right"
            onClick={(e) => (on ? openSwitcher(e.currentTarget, { beside: true }) : switchTo(w))}
          >
            <WorkspaceChip workspace={w} />
            <i className={'w-dot' + (fresh ? ' show' : '')} />
          </button>
        )
      })}
      <button className="w-add" aria-label={CREATE} data-tip={CREATE} data-tip-side="right" onClick={() => useUi.getState().setNewWorkspace(true)}>
        <Icon name="plus" />
      </button>
    </nav>
  )
}
