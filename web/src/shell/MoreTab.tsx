import { useSession } from '../session'
import { Icon } from '../ui/icons'
import { openMenu, type MenuItem } from '../ui/menu'
import { CHANGE_SERVER_LABEL, changeServer, offersChangeServer, useAppWindow } from './appWindow'
import { GET_STARTED } from './getStarted'
import { pickStepItem, stepItems } from './GetStarted'
import { leavePage, showPage } from './setup/actions'
import { PAGE_ROW, isTheirTurn, pageRow } from './setup/row'
import { isOnPhone, setUpNow, useSetUp } from './setup/useSetUp'
import { goTo } from './navigator'
import { path } from './routes'
import { getStartedNow, useGetStarted } from './useGetStarted'
import { openUpdate, updateLabel, updateNow, useShownUpdate } from './useUpdate'
import { useElsewhere, useWaiting } from './waiting'
import { pickWhatsNew, whatsNewItems } from './WhatsNew'
import { createWorkspaceItem, membersItem, pickWorkspaceItem, settingsItem, workspaceRows } from './WorkspaceSwitcher'
import { useWorkspaces, workspaceNow } from './workspaces'

const TITLE = 'More'
/** What the tab's name adds for what its dot stands for. */
const NEWS = 'new in another workspace'
const RELEASE = 'new version'
const UPDATE = 'update'
const PROFILE = 'profile'
const CHANGE_SERVER = 'change-server'

/** What is left to get started: the row of the page, for who has one, or today's three steps. */
function firstRows(): MenuItem[] {
  const setUp = setUpNow()
  if (isOnPhone(setUp)) return [pageRow(setUp!)]
  const steps = getStartedNow()
  return steps ? stepItems(steps) : []
}

function items(): MenuItem[] {
  const rows = workspaceRows()
  const here = workspaceNow()
  const first = firstRows()
  const places = [
    ...(rows.length > 1 ? rows : []),
    ...(here ? [settingsItem(`${here.name} settings`)] : []),
    createWorkspaceItem(),
  ]
  const release = updateNow()
  const update: MenuItem[] = release
    ? [{ id: UPDATE, label: updateLabel(release), lead: <Icon name="circle-arrow-up" size="sm" />, divided: !!first.length }]
    : []
  if (first.length || release) places[0] = { ...places[0], divided: true }
  return [
    ...first,
    ...update,
    ...places,
    { ...membersItem(), divided: true },
    { id: PROFILE, label: 'Profile', lead: <Icon name="user-round" size="sm" /> },
    ...whatsNewItems(),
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
      if (id === PAGE_ROW) return showPage()
      leavePage()
      if (pickStepItem(id) || pickWhatsNew(id)) return
      if (id === UPDATE) openUpdate(anchor)
      else if (id === PROFILE) goTo(path.member(useSession.getState().member!.id))
      else if (id === CHANGE_SERVER) changeServer()
      else pickWorkspaceItem(id)
    },
  })
}

/**
 * The last tab of a phone. Closed, its dot says that another workspace has something new, that a step of Get started is
 * open or that a newer release is out; its menu says which.
 */
export function MoreTab({ on }: { on: boolean }) {
  const news = useElsewhere().length > 0
  const setUp = useSetUp()
  const steps = useGetStarted()
  const starting = isOnPhone(setUp) ? isTheirTurn(setUp!) : !!steps
  const release = !!useShownUpdate()
  const name = [TITLE, ...(starting ? [GET_STARTED] : []), ...(release ? [RELEASE] : []), ...(news ? [NEWS] : [])].join(', ')
  return (
    <button className={'tab' + (on ? ' on' : '')} aria-haspopup="menu" aria-label={name} onClick={(e) => openMore(e.currentTarget)}>
      <Icon name="ellipsis" />
      {(news || starting || release) && <i className="ws-dot" />}
      <span>{TITLE}</span>
    </button>
  )
}
