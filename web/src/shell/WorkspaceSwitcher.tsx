import type { Workspace } from '../api'
import { Icon } from '../ui/icons'
import { openMenu, type MenuItem } from '../ui/menu'
import { useUi } from '../ui/state'
import { goToWorkspace } from './latestView'
import { goTo } from './navigator'
import { ROLE_NAMES } from './roles'
import { path, samePageIn } from './routes'
import { elsewhere, useWaiting } from './waiting'
import { GET_STARTED } from './getStarted'
import { hasHiddenSteps } from './setup/useSetUp'
import { bringBackSteps } from './useGetStarted'
import { WorkspaceChip } from './WorkspaceChip'
import { placeKeys } from './workspaceKeys'
import { inBar, shownInBar, useWorkspace, useWorkspaces, workspaceNow } from './workspaces'

const TITLE = 'Workspaces'
const SETTINGS = 'settings'
const MEMBERS = 'members'
const INVITE = 'invite'
const CONNECT = 'connect'
const NEW_PROJECT = 'new-project'
const CREATE = 'create'
const STEPS = 'get-started'

const icon = (name: string) => <Icon name={name} size="sm" />

/** The rows this menu shares with the one of a phone. */
export const settingsItem = (label: string): MenuItem => ({ id: SETTINGS, label, lead: icon('settings') })
export const membersItem = (): MenuItem => ({ id: MEMBERS, label: 'Members', lead: icon('users') })
export const createWorkspaceItem = (): MenuItem => ({ id: CREATE, label: 'Create a workspace', lead: icon('plus') })

const actionItems = (name: string, divided: boolean): MenuItem[] => [
  { ...settingsItem('Workspace settings'), group: name, divided },
  membersItem(),
  { id: INVITE, label: 'Invite a human', lead: icon('plus') },
  { id: CONNECT, label: 'Connect an agent', lead: icon('plug') },
  { id: NEW_PROJECT, label: 'New project', lead: icon('box') },
  ...(hasHiddenSteps() ? [{ id: STEPS, label: GET_STARTED, lead: icon('list-checks') }] : []),
]

function act(id: string) {
  const ui = useUi.getState()
  if (id === SETTINGS) goTo(path.settings)
  else if (id === MEMBERS) goTo(path.members)
  else if (id === INVITE) ui.setInvite(true)
  else if (id === CONNECT) ui.setConnect(true)
  else if (id === NEW_PROJECT) ui.setNewProject(true)
  else if (id === STEPS) bringBackSteps()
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

/** Opens it where I was in it last, or else on the kind of page I am on. */
export function switchTo(to: Workspace) {
  if (to.id !== useWorkspaces.getState().open) goToWorkspace(to, samePageIn(to.slug, window.location.pathname))
}

/** The one at this place in the list, from 0, if there is one. */
export function openWorkspaceAt(place: number) {
  const to = useWorkspaces.getState().list[place]
  if (to) switchTo(to)
}

/** A workspace opens; any other row does what it says. */
export function pickWorkspaceItem(id: string) {
  const to = useWorkspaces.getState().list.find((w) => w.id === id)
  if (to) switchTo(to)
  else act(id)
}

/** What can be done in the workspace on screen, and a new one. It starts with the only one I have, which is not in the bar. */
export function openSwitcher(anchor: Element) {
  const itemsNow = (): MenuItem[] => {
    const here = workspaceNow()
    const rows = inBar(useWorkspaces.getState().list) ? [] : workspaceRows()
    return [...rows, ...(here ? actionItems(here.name, rows.length > 0) : []), { ...createWorkspaceItem(), divided: true }]
  }
  openMenu(anchor, {
    sig: 'workspace',
    kind: 'pick',
    title: TITLE,
    search: false,
    items: itemsNow(),
    itemsNow,
    selected: () => [useWorkspaces.getState().open ?? ''],
    startOnSelected: true,
    onPick: pickWorkspaceItem,
  })
}

/** The workspaces that the bar has no room for while `here` is open, each with its key: its place among all of them. */
export function openHidden(anchor: Element, here: string) {
  const itemsNow = (): MenuItem[] => {
    const shown = new Set(shownInBar(useWorkspaces.getState().list, here).map((w) => w.id))
    return workspaceRows().flatMap((row, place) => (shown.has(row.id) ? [] : [{ ...row, note: undefined, hint: placeKeys(place) }]))
  }
  openMenu(anchor, {
    sig: 'workspaces-hidden',
    kind: 'pick',
    title: TITLE,
    search: false,
    items: itemsNow(),
    itemsNow,
    onItemsChange: useWaiting.subscribe,
    selected: () => [],
    onPick: pickWorkspaceItem,
  })
}

/** The workspace on screen, over the sidebar. Its chip is in the bar when that has them. */
export function WorkspaceButton() {
  const workspace = useWorkspace()
  const chipInBar = useWorkspaces((s) => inBar(s.list))
  if (!workspace) return null
  return (
    <button className="ws-btn" aria-haspopup="menu" onClick={(e) => openSwitcher(e.currentTarget)}>
      {!chipInBar && <WorkspaceChip workspace={workspace} />}
      <span className="ws-name">{workspace.name}</span>
      <Icon name="chevron-down" size="sm" className="ws-caret" />
    </button>
  )
}
