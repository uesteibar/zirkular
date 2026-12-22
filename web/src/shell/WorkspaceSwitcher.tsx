import { Icon } from '../ui/icons'
import { openMenu, type MenuItem } from '../ui/menu'
import { useUi } from '../ui/state'
import { goTo } from './navigator'
import { ROLE_NAMES } from './roles'
import { path, samePageIn } from './routes'
import { elsewhere, useElsewhere, useWaiting } from './waiting'
import { WorkspaceChip } from './WorkspaceChip'
import { useWorkspace, useWorkspaces, workspaceNow } from './workspaces'

const TITLE = 'Workspaces'
const NEWS = 'New in another workspace'
const SETTINGS = 'settings'
const MEMBERS = 'members'
const INVITE = 'invite'
const CONNECT = 'connect'
const NEW_PROJECT = 'new-project'
const CREATE = 'create'

const icon = (name: string) => <Icon name={name} size="sm" />

/** The rows this menu shares with the one of a phone. */
export const settingsItem = (label: string): MenuItem => ({ id: SETTINGS, label, lead: icon('settings') })
export const membersItem = (): MenuItem => ({ id: MEMBERS, label: 'Members', lead: icon('users') })
export const createWorkspaceItem = (): MenuItem => ({ id: CREATE, label: 'Create a workspace', lead: icon('plus') })

const actionItems = (name: string): MenuItem[] => [
  { ...settingsItem('Workspace settings'), group: name, divided: true },
  membersItem(),
  { id: INVITE, label: 'Invite a human', lead: icon('plus') },
  { id: CONNECT, label: 'Connect an agent', lead: icon('plug') },
  { id: NEW_PROJECT, label: 'New project', lead: icon('box') },
]

function act(id: string) {
  const ui = useUi.getState()
  if (id === SETTINGS) goTo(path.settings)
  else if (id === MEMBERS) goTo(path.members)
  else if (id === INVITE) ui.setInvite(true)
  else if (id === CONNECT) ui.setConnect(true)
  else if (id === NEW_PROJECT) ui.setNewProject(true)
  else ui.setNewWorkspace(true)
}

/** A row per workspace I am in, with how much is new in the others. */
export function workspaceRows(): MenuItem[] {
  const { list, open } = useWorkspaces.getState()
  const news = elsewhere(list, useWaiting.getState().rows, open)
  return list.map((w) => ({
    id: w.id,
    label: w.name,
    lead: <WorkspaceChip workspace={w} />,
    group: TITLE,
    count: news.find((n) => n.workspace.id === w.id)?.count,
    note: ROLE_NAMES[w.role],
  }))
}

/** A workspace opens on the kind of page I am on; any other row does what it says. */
export function pickWorkspaceItem(id: string) {
  const { list, open } = useWorkspaces.getState()
  const to = list.find((w) => w.id === id)
  if (!to) act(id)
  else if (id !== open) goTo(samePageIn(to.slug, window.location.pathname))
}

/** My workspaces, what can be done in the one on screen, and a new one. */
export function openSwitcher(anchor: Element) {
  const itemsNow = (): MenuItem[] => {
    const here = workspaceNow()
    return [...workspaceRows(), ...(here ? actionItems(here.name) : []), { ...createWorkspaceItem(), divided: true }]
  }
  openMenu(anchor, {
    sig: 'workspace',
    kind: 'pick',
    title: TITLE,
    search: false,
    items: itemsNow(),
    itemsNow,
    onItemsChange: useWaiting.subscribe,
    selected: () => [useWorkspaces.getState().open ?? ''],
    startOnSelected: true,
    onPick: pickWorkspaceItem,
  })
}

/** The workspace on screen, over the sidebar. Closed, it says that another one has something new; its menu says which one and how much. */
export function WorkspaceButton() {
  const workspace = useWorkspace()
  const news = useElsewhere().length > 0
  if (!workspace) return null
  return (
    <button className="ws-btn" aria-haspopup="menu" onClick={(e) => openSwitcher(e.currentTarget)}>
      <WorkspaceChip workspace={workspace} />
      <span className="ws-name">{workspace.name}</span>
      {news && <i className="ws-dot" title={NEWS} role="img" aria-label={NEWS} />}
      <Icon name="chevron-down" size="sm" className="ws-caret" />
    </button>
  )
}
