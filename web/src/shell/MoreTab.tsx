import { useSession } from '../session'
import { Icon } from '../ui/icons'
import { openMenu, type MenuItem } from '../ui/menu'
import { CHANGE_SERVER_LABEL, changeServer, offersChangeServer, useAppWindow } from './appWindow'
import { goTo } from './navigator'
import { path } from './routes'
import { useElsewhere, useWaiting } from './waiting'
import { createWorkspaceItem, membersItem, pickWorkspaceItem, settingsItem, workspaceRows } from './WorkspaceSwitcher'
import { useWorkspaces, workspaceNow } from './workspaces'

const TITLE = 'More'
const TITLE_WITH_NEWS = 'More, new in another workspace'
const PROFILE = 'profile'
const CHANGE_SERVER = 'change-server'

function items(): MenuItem[] {
  const rows = workspaceRows()
  const here = workspaceNow()
  return [
    ...(rows.length > 1 ? rows : []),
    ...(here ? [settingsItem(`${here.name} settings`)] : []),
    createWorkspaceItem(),
    { ...membersItem(), divided: true },
    { id: PROFILE, label: 'Profile', lead: <Icon name="user-round" size="sm" /> },
    ...(offersChangeServer(useAppWindow.getState().os) ? [{ id: CHANGE_SERVER, label: CHANGE_SERVER_LABEL, lead: <Icon name="globe" size="sm" /> }] : []),
  ]
}

/** On a phone, where there is no sidebar: my workspaces, and the pages without a tab of their own. */
export function openMore(anchor: Element) {
  openMenu(anchor, {
    sig: 'more',
    kind: 'pick',
    title: TITLE,
    search: false,
    items: items(),
    itemsNow: items,
    onItemsChange: useWaiting.subscribe,
    selected: () => [useWorkspaces.getState().open ?? ''],
    startOnSelected: true,
    onPick: (id) => {
      if (id === PROFILE) goTo(path.member(useSession.getState().member!.id))
      else if (id === CHANGE_SERVER) changeServer()
      else pickWorkspaceItem(id)
    },
  })
}

/** The last tab of a phone. Closed, it says that another workspace has something new; its menu says which one and how much. */
export function MoreTab({ on }: { on: boolean }) {
  const news = useElsewhere().length > 0
  return (
    <button className={'tab' + (on ? ' on' : '')} aria-haspopup="menu" aria-label={news ? TITLE_WITH_NEWS : TITLE} onClick={(e) => openMore(e.currentTarget)}>
      <Icon name="ellipsis" />
      {news && <i className="ws-dot" />}
      <span>{TITLE}</span>
    </button>
  )
}
