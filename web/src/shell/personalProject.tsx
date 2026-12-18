import { useEffect, useRef } from 'react'
import { useShallow } from 'zustand/react/shallow'
import { Link, matchPath, useLocation } from 'react-router'
import { inviteAgent, removeAgent, renameProject } from '../replica/actions'
import { invitedAgents, isPersonal } from '../replica/personal'
import { activeMembers, projectEpics } from '../replica/select'
import { useReplica } from '../replica/store'
import type { Project } from '../replica/types'
import { useSession } from '../session'
import { Icon } from '../ui/icons'
import { IconMore } from '../ui/icons-more'
import { openMenu } from '../ui/menu'
import { AvById } from '../ui/people'
import { useUi } from '../ui/state'
import '../styles/personal.css'
import { NavCaret } from './NavCaret'
import { path } from './routes'

const TOOLTIP = 'Only you can see this'
const TOOLTIP_OWNER = `${TOOLTIP}. Click to choose the agents that see it`
const MENU_RENAME = 'rename'
const MENU_INVITE = 'invite'
const ALLOWED_AGENTS = 'Allowed agents'

/** The row above the shared projects: the lock says who can see it, the menu renames it and invites agents. */
export function PersonalProjectRow({ project, open, onToggle }: { project: Project; open: boolean; onToggle: () => void }) {
  const renaming = useUi((s) => s.renaming === project.id)
  const hasEpics = useReplica((s) => projectEpics(s.view, project.id).length > 0)
  const { pathname } = useLocation()
  if (renaming) return <PersonalRename project={project} />
  const active = !!matchPath({ path: path.project(project.id), end: true }, pathname)
  return (
    <div className="nav-row personal-row">
      <Link className={`nav-item${active ? ' on' : ''}`} to={path.project(project.id)} data-tip={TOOLTIP}>
        <IconMore name="lock" />
        <span className="nav-name">{project.name}</span>
        {hasEpics && <NavCaret open={open} onToggle={onToggle} />}
      </Link>
      <button
        className="row-more"
        aria-label={`${project.name} menu`}
        aria-haspopup="menu"
        onClick={(e) => openPersonalMenu(project, e.currentTarget)}
      >
        <Icon name="ellipsis" size="sm" />
      </button>
    </div>
  )
}

export function openPersonalMenu(project: Project, anchor: Element) {
  const mine = project.owner_id === useSession.getState().member?.id
  openMenu(anchor, {
    sig: 'personal-' + project.id,
    kind: 'pick',
    title: project.name,
    search: false,
    items: [
      { id: MENU_RENAME, label: 'Rename', lead: <Icon name="pencil" size="sm" /> },
      // Only the owner lets agents in or out: the server refuses anyone else.
      ...(mine ? [{ id: MENU_INVITE, label: ALLOWED_AGENTS, lead: <Icon name="plug" size="sm" /> }] : []),
    ],
    selected: () => [],
    onPick: (id) => {
      if (id === MENU_RENAME) useUi.getState().setRenaming(project.id)
      // The menu closes right after this runs, and would close the picker with it.
      else setTimeout(() => openInviteMenu(project.id, anchor))
    },
  })
}

const AGENTS_GROUP = 'Agents'
const MAX_HEADER_AVATARS = 4

/** The standard multi-select picker: ticking an agent invites it at once, ticking it again takes it out. */
export function openInviteMenu(projectId: string, anchor: Element) {
  const agents = () =>
    activeMembers(useReplica.getState().view, 'agent').map((a) => ({
      id: a.id,
      label: a.name,
      lead: <AvById id={a.id} />,
      group: AGENTS_GROUP,
    }))
  const invited = () => useReplica.getState().view.projects[projectId]?.agents ?? []
  openMenu(anchor, {
    sig: 'personal-invite-' + projectId,
    kind: 'pick',
    title: ALLOWED_AGENTS,
    multi: true,
    items: agents(),
    itemsNow: agents,
    selected: invited,
    placeholder: 'Find an agent…',
    onPick: (id) => void (invited().includes(id) ? removeAgent(projectId, id) : inviteAgent(projectId, id)),
  })
}

/** In the project header: the agents that see this project, and for its owner a way to change who. */
export function PersonalHeaderPeople({ project }: { project: Project }) {
  const me = useSession((s) => s.member?.id)
  const agents = useReplica(useShallow((s) => invitedAgents(s.view, s.view.projects[project.id] ?? project)))
  const mine = project.owner_id === me
  if (!isPersonal(project)) return null
  const label = agents.length ? `Only you and ${agents.map((m) => m.short).join(', ')} see this` : mine ? TOOLTIP_OWNER : TOOLTIP
  const avatars = agents.slice(0, MAX_HEADER_AVATARS).map((m) => <AvById key={m.id} id={m.id} size="s16" />)
  if (!mine)
    return (
      <span className="personal-people" data-tip={label} aria-label={label}>
        {avatars}
      </span>
    )
  return (
    <button
      className="personal-people"
      data-tip={label}
      aria-label={agents.length ? `${label}. Change the allowed agents` : label}
      aria-haspopup="menu"
      onClick={(e) => openInviteMenu(project.id, e.currentTarget)}
    >
      {avatars}
      {!agents.length && <Icon name="plug" size="sm" />}
    </button>
  )
}

/** The name becomes an input in place: Enter saves, Escape or leaving cancels. */
function PersonalRename({ project }: { project: Project }) {
  const input = useRef<HTMLInputElement>(null)
  const done = useRef(false)
  useEffect(() => {
    input.current?.focus()
    input.current?.select()
  }, [])
  const finish = (save: boolean) => {
    if (done.current) return
    done.current = true
    useUi.getState().setRenaming(null)
    if (save) void renameProject(project.id, input.current?.value ?? '')
  }
  return (
    <div className="nav-item renaming">
      <IconMore name="lock" />
      <input
        ref={input}
        className="rename-in"
        defaultValue={project.name}
        aria-label="Project name"
        autoComplete="off"
        onKeyDown={(e) => {
          if (e.key === 'Enter') finish(true)
          else if (e.key === 'Escape') finish(false)
        }}
        onBlur={() => finish(false)}
      />
    </div>
  )
}

