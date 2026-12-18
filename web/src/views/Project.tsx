import { useShallow } from 'zustand/react/shallow'
import { Link, useNavigate, useParams } from 'react-router'
import { activeClaim } from '../replica/claims'
import { projectEpics, projectIssues } from '../replica/select'
import { useReplica } from '../replica/store'
import { NewIssueButton, Sep, Topbar } from '../shell/Topbar'
import { path } from '../shell/routes'
import { Icon } from '../ui/icons'
import { useNow } from '../ui/time'
import { openMenu } from '../ui/menu'
import { useUi, type Layout } from '../ui/state'
import { openNewEpic } from '../shell/epics'
import { EpicHeader, openEpicMenu } from '../shell/EpicUi'
import { Board } from './board/Board'
import { effectiveGrouping, GROUPING_LABEL, type Grouping } from './board/lanes'
import { useFlash } from './flash'
import { GroupedIssues } from './IssueRow'
import { NotFound } from './NotFound'

const UNCLAIMED_TIP = 'Unclaimed: nobody is working on it right now. Click to show only these issues.'
const CLAIMED_TOO_TIP = 'Showing only unclaimed issues. Click to show all.'

const LAYOUTS: { id: Layout; icon: string; label: string }[] = [
  { id: 'list', icon: 'list', label: 'List' },
  { id: 'board', icon: 'kanban', label: 'Board' },
]

/** The project and epic page: epic tabs, a List/Board switch, and the issues in either layout. */
export function Project() {
  const { id = '', epicId } = useParams()
  const navigate = useNavigate()
  const layout = useUi((s) => s.layout)
  const groupBy = useUi((s) => s.groupBy)
  const project = useReplica((s) => s.view.projects[id])
  const epic = useReplica((s) => (epicId ? s.view.epics[epicId] : undefined))
  const epics = useReplica(useShallow((s) => projectEpics(s.view, id)))
  const everyIssue = useReplica(useShallow((s) => projectIssues(s.view, id, epicId)))
  const unclaimedOnly = useUi((s) => s.unclaimedOnly)
  const now = useNow()
  const issues = unclaimedOnly ? everyIssue.filter((i) => !activeClaim(i, now)) : everyIssue
  useFlash()
  if (!project || (epicId && !epic)) return <NotFound />
  const crumbs = epic ? (
    <>
      <Link className="hide-m" to={path.project(project.id)}>
        {project.name}
      </Link>
      <Sep />
      <b>{epic.name}</b>
    </>
  ) : (
    <b>{project.name}</b>
  )
  const tabs: [string, string][] = [['', 'All issues'], ...epics.map((e): [string, string] => [e.id, e.name])]
  const scope = project.id + (epic?.id ?? '')
  const by = effectiveGrouping(groupBy, !!epic)
  const tabList = (
    <div className="tabs-scroll">
      <div className="seg" role="tablist">
        {tabs.map(([eid, name]) => (
          <button
            key={eid}
            role="tab"
            className={(epicId ?? '') === eid ? 'on' : ''}
            onClick={() => void navigate(path.project(project.id, eid))}
          >
            {name}
          </button>
        ))}
      </div>
      <button className="epic-add" onClick={(e) => openNewEpic({ projectId: project.id, anchor: e.currentTarget })}>
        <Icon name="plus" size="sm" />
        Epic
      </button>
    </div>
  )
  const right = (
    <>
      <LayoutSwitch />
      <NewIssueButton iconOnly={!!epic} />
      {epic && (
        <button className="icon-btn more" onClick={(e) => openEpicMenu(epic.id, e.currentTarget, 'page')} title="More" aria-label="Epic menu" aria-haspopup="menu">
          <Icon name="ellipsis" />
        </button>
      )}
    </>
  )
  const header = epic && <EpicHeader epic={epic} issues={everyIssue} />
  const back = epic ? path.project(project.id) : path.projects
  if (layout === 'board')
    return (
      <>
        <Topbar crumbs={crumbs} right={right} back={back} />
        <div className="content boardc">
          <div className="view-head">
            {tabList}
            <UnclaimedToggle />
            <GroupButton by={by} onEpic={!!epic} />
          </div>
          {header}
          <Board projectId={project.id} scope={scope} issues={issues} by={by} hideEpic={!!epic} />
        </div>
      </>
    )
  return (
    <>
      <Topbar crumbs={crumbs} right={right} back={back} />
      <div className="content" id="list">
        <div className="view-head">
          {tabList}
          <UnclaimedToggle />
        </div>
        {header}
        <GroupedIssues issues={issues} scope={scope} hideEpic={!!epic} />
      </div>
    </>
  )
}

/** Hides what someone is handling now, to see what is free to pick up. */
function UnclaimedToggle() {
  const on = useUi((s) => s.unclaimedOnly)
  const toggle = useUi((s) => s.toggleUnclaimedOnly)
  return (
    <button
      className={'chip filter-chip' + (on ? ' on' : '')}
      aria-pressed={on}
      data-tip={on ? CLAIMED_TOO_TIP : UNCLAIMED_TIP}
      onClick={toggle}
    >
      <Icon name="user-round-x" />
      Unclaimed
      {on && <Icon name="x" />}
    </button>
  )
}

function LayoutSwitch() {
  const layout = useUi((s) => s.layout)
  const setLayout = useUi((s) => s.setLayout)
  return (
    <div className="seg" role="radiogroup" aria-label="Layout">
      {LAYOUTS.map((l) => (
        <button
          key={l.id}
          role="radio"
          aria-checked={layout === l.id}
          className={layout === l.id ? 'on' : ''}
          title={`${l.label} (⌘B)`}
          onClick={() => setLayout(l.id)}
        >
          <Icon name={l.icon} />
          <span className="lbl">{l.label}</span>
        </button>
      ))}
    </div>
  )
}

const GROUP_MENU_SIG = 'groupby'

function GroupButton({ by, onEpic }: { by: Grouping; onEpic: boolean }) {
  return (
    <button
      className="btn ghost group-btn"
      data-menu="groupby"
      title="Group the board into lanes"
      onClick={(e) => {
        const items = [
          { id: 'none', label: 'No lanes', lead: <Icon name="kanban" size="sm" /> },
          // Every issue on an epic page has that epic: lanes by epic would be one lane.
          ...(onEpic ? [] : [{ id: 'epic', label: 'Epic', lead: <Icon name="layers" size="sm" /> }]),
          { id: 'assignee', label: 'Assignee', lead: <Icon name="user-round" size="sm" /> },
        ]
        openMenu(e.currentTarget, {
          sig: GROUP_MENU_SIG,
          kind: 'pick',
          title: 'Lanes',
          search: false,
          items,
          selected: () => [useUi.getState().groupBy],
          onPick: (v) => useUi.getState().setGroupBy(v as Grouping),
        })
      }}
    >
      <Icon name="rows-3" size="sm" />
      <span className="lbl">Lanes:</span>
      <b>{GROUPING_LABEL[by]}</b>
      <Icon name="chevron-down" size="sm" />
    </button>
  )
}
