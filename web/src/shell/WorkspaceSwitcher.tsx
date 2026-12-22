import { Icon } from '../ui/icons'
import { openMenu, type MenuItem } from '../ui/menu'
import { isMobile, useUi } from '../ui/state'
import { goTo } from './navigator'
import { ROLE_NAMES } from './roles'
import { path, samePageIn } from './routes'
import { elsewhere, useElsewhere, useWaiting } from './waiting'
import { WorkspaceChip } from './WorkspaceChip'
import { useWorkspace, useWorkspaces } from './workspaces'

const TITLE = 'Workspaces'
const NEWS = 'New in another workspace'
const SETTINGS = 'settings'
const MEMBERS = 'members'
const INVITE = 'invite'
const CONNECT = 'connect'
const NEW_PROJECT = 'new-project'
const CREATE = 'create'

const icon = (name: string) => <Icon name={name} size="sm" />

function actionItems(name: string): MenuItem[] {
  // On a phone the tab bar has Members, and that page has the rest.
  if (isMobile()) return [{ id: SETTINGS, label: `${name} settings`, lead: icon('settings'), divided: true }]
  return [
    { id: SETTINGS, label: 'Workspace settings', lead: icon('settings'), group: name, divided: true },
    { id: MEMBERS, label: 'Members', lead: icon('users') },
    { id: INVITE, label: 'Invite a human', lead: icon('plus') },
    { id: CONNECT, label: 'Connect an agent', lead: icon('plug') },
    { id: NEW_PROJECT, label: 'New project', lead: icon('box') },
  ]
}

function act(id: string) {
  const ui = useUi.getState()
  if (id === SETTINGS) goTo(path.settings)
  else if (id === MEMBERS) goTo(path.members)
  else if (id === INVITE) ui.setInvite(true)
  else if (id === CONNECT) ui.setConnect(true)
  else if (id === NEW_PROJECT) ui.setNewProject(true)
  else ui.setNewWorkspace(true)
}

/** My workspaces, what can be done in the one on screen, and a new one. */
export function openSwitcher(anchor: Element) {
  const itemsNow = (): MenuItem[] => {
    const { list, open } = useWorkspaces.getState()
    const news = elsewhere(list, useWaiting.getState().rows, open)
    const here = list.find((w) => w.id === open)
    return [
      ...list.map((w) => ({
        id: w.id,
        label: w.name,
        lead: <WorkspaceChip workspace={w} />,
        group: isMobile() ? undefined : TITLE,
        count: news.find((n) => n.workspace.id === w.id)?.count,
        note: ROLE_NAMES[w.role],
      })),
      ...(here ? actionItems(here.name) : []),
      { id: CREATE, label: 'Create a workspace', lead: icon('plus'), divided: !isMobile() },
    ]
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
    onPick: (id) => {
      const { list, open } = useWorkspaces.getState()
      const to = list.find((w) => w.id === id)
      if (!to) act(id)
      else if (id !== open) goTo(samePageIn(to.slug, window.location.pathname))
    },
  })
}

/** Closed, it says that another workspace has something new; its menu says which one and how much. */
function Switcher({ className }: { className: string }) {
  const workspace = useWorkspace()
  const news = useElsewhere().length > 0
  if (!workspace) return null
  return (
    <button className={className} aria-haspopup="menu" onClick={(e) => openSwitcher(e.currentTarget)}>
      <WorkspaceChip workspace={workspace} />
      <span className="ws-name">{workspace.name}</span>
      {news && <i className="ws-dot" title={NEWS} role="img" aria-label={NEWS} />}
      <Icon name="chevron-down" size="sm" className="ws-caret" />
    </button>
  )
}

/** The workspace on screen, over the sidebar: it opens the switcher. */
export const WorkspaceButton = () => <Switcher className="ws-btn" />

/** The same at the top of a root page on a phone, where there is no sidebar. */
export const WorkspacePill = () => <Switcher className="ws-pill show-m" />
