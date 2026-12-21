import { useEffect, useRef } from 'react'
import { Link, matchPath, useLocation } from 'react-router'
import { renameProject } from '../replica/actions'
import type { Project } from '../replica/types'
import { useSession } from '../session'
import { Icon } from '../ui/icons'
import { IconMore } from '../ui/icons-more'
import { openMenu } from '../ui/menu'
import { ARCHIVED_EPICS, archivedEpicsItem, openArchivedEpics } from './archivedEpicsItem'
import { openRecurring, RECURRING, recurringItem } from './recurringItem'
import { useUi } from '../ui/state'
import '../styles/personal.css'
import { path } from './routes'
import { railTip } from './railTip'
import { ALLOWED_AGENTS, choosesAgents, openAgentsMenu } from './allowedAgents'

const TOOLTIP = 'Only you can see this'
const MENU_RENAME = 'rename'
const MENU_INVITE = 'invite'

/** The row above the shared projects: the lock says who can see it, the menu renames it and invites agents. */
export function PersonalProjectRow({ project }: { project: Project }) {
  const renaming = useUi((s) => s.renaming === project.id)
  const rail = useUi((s) => s.sideRail)
  const { pathname } = useLocation()
  if (renaming) return <PersonalRename project={project} />
  const active = !!matchPath({ path: path.project(project.id), end: true }, pathname)
  return (
    <div className="nav-row personal-row">
      <Link
        className={`nav-item${active ? ' on' : ''}`}
        to={path.project(project.id)}
        {...(rail ? railTip(rail, `${project.name} · ${TOOLTIP}`) : { 'data-tip': TOOLTIP })}
      >
        <IconMore name="lock" />
        <span className="nav-label nav-name">{project.name}</span>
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
  openMenu(anchor, {
    sig: 'personal-' + project.id,
    kind: 'pick',
    title: project.name,
    search: false,
    items: [
      { id: MENU_RENAME, label: 'Rename', lead: <Icon name="pencil" size="sm" /> },
      // Only the owner lets agents in or out: the server refuses anyone else.
      ...(choosesAgents(project, useSession.getState().member) ? [{ id: MENU_INVITE, label: ALLOWED_AGENTS, lead: <Icon name="plug" size="sm" /> }] : []),
      ...recurringItem(project.id),
      ...archivedEpicsItem(project.id),
    ],
    selected: () => [],
    onPick: (id) => {
      if (id === MENU_RENAME) useUi.getState().setRenaming(project.id)
      else if (id === ARCHIVED_EPICS) openArchivedEpics(project.id)
      else if (id === RECURRING) openRecurring(project.id)
      // The menu closes right after this runs, and would close the picker with it.
      else setTimeout(() => openAgentsMenu(project.id, anchor))
    },
  })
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

