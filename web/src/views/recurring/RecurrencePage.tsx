import type { ReactNode } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import type { Occurrence, RecurrenceCopy } from '../../api'
import { useTextField } from '../../editor/useTextField'
import { saveRecurrenceText, setRecurrencePaused } from '../../replica/recurrenceActions'
import { COMPLEXITY_LABEL } from '../../replica/select'
import { useReplica } from '../../replica/store'
import type { Recurrence, RecurrenceRead } from '../../replica/types'
import { path } from '../../shell/routes'
import { Sep, Topbar } from '../../shell/Topbar'
import { isClosed, isoDay } from '../../ui/dueDate'
import { Icon, StatusIcon } from '../../ui/icons'
import { AvById, useMember } from '../../ui/people'
import { ProjectIcon } from '../../ui/ProjectIcon'
import { nextRows } from '../../ui/repeat'
import { openRepeat } from '../../ui/RepeatPicker'
import { useNow } from '../../ui/time'
import { dayTitle } from '../daily/days'
import { RailSection } from '../issue/Rail'
import { RecurrenceDescription, TitleField } from '../IssueEdit'
import { NotFound } from '../NotFound'
import { openRecurrenceMenu } from './recurrenceMenu'
import { openRecurrenceProp, type RecurrencePropKind } from './recurrenceProps'
import { loadUpcoming, UPCOMING_FUTURE } from './upcoming'
import { useRead, useRecurrenceRead } from './useReads'

export const PAUSED_NOTE = 'Paused. Periods are skipped until you resume; open copies stay.'
export const EACH_COPY_NOTE = 'Each copy starts in Todo, due on its day.'

/** A recurring issue on its own page: what every copy starts as, the rule, what comes next and what it made. */
export function RecurrencePage() {
  const { id = '', recurrenceId = '' } = useParams()
  const navigate = useNavigate()
  const rec = useReplica((s) => s.view.recurrences[recurrenceId])
  const project = useReplica((s) => s.view.projects[id])
  const read = useRecurrenceRead(recurrenceId)
  if (!rec || !project || rec.project_id !== project.id) return <NotFound />
  const list = path.recurring(project.id)
  const more = (anchor: Element) => openRecurrenceMenu(rec.id, anchor, () => void navigate(list))
  const crumbs = (
    <>
      <Link className="crumb-proj" to={path.project(project.id)}>
        <ProjectIcon id={project.id} size="sm" />
        <span className="crumb-name">{project.name}</span>
      </Link>
      <Sep />
      <span className="show-m crumb-dot">·</span>
      <Link to={list}>Recurring</Link>
      <span className="hide-m rec-crumb">
        <Sep />
        <span className="crumb-title">{rec.template.title}</span>
      </span>
      <button type="button" className="icon-btn ghost crumb-more" onClick={(e) => more(e.currentTarget)} data-tip="More" aria-label="More" aria-haspopup="menu">
        <Icon name="ellipsis" />
      </button>
    </>
  )
  return (
    <>
      <Topbar crumbs={crumbs} back={list} />
      <div className="content">
        <div className="issue">
          <div className="issue-main">
            <div className="issue-inner">
              <RecurrenceMain key={rec.id} rec={rec} read={read?.recurrence} copies={read?.copies} />
            </div>
          </div>
          <RecurrenceRail rec={rec} />
        </div>
      </div>
    </>
  )
}

function RecurrenceMain({ rec, read, copies }: { rec: Recurrence; read?: RecurrenceRead; copies?: RecurrenceCopy[] }) {
  const title = useTextField({
    id: rec.id,
    field: 'title',
    stored: rec.template.title,
    write: (to, opts) => saveRecurrenceText(rec.id, 'title', to, opts),
  })
  return (
    <>
      {rec.paused && (
        <div className="banner">
          <Icon name="pause" />
          <span>{PAUSED_NOTE}</span>
          <button className="btn" onClick={() => void setRecurrencePaused(rec.id, false)}>
            <Icon name="play" size="sm" />
            Resume
          </button>
        </div>
      )}
      <div className="rec-kicker">
        <Icon name="repeat" size="sm" />
        Recurring issue · makes a new copy each period
      </div>
      <TitleField text={title} />
      <div className="mprops">
        <RecurrenceChips rec={rec} />
      </div>
      <RecurrenceDescription rec={rec} />
      <Upcoming rec={rec} read={read} />
      <Copies copies={copies} />
    </>
  )
}

const repeatOf = (rec: Recurrence) => (anchor: Element) => openRepeat(anchor, { kind: 'recurrence', id: rec.id })

function PropButton({ kind, rec, className, title, children }: { kind: RecurrencePropKind; rec: Recurrence; className: string; title?: string; children: ReactNode }) {
  return (
    <button type="button" className={className} title={title} data-menu={kind} onClick={(e) => openRecurrenceProp(kind, rec.id, e.currentTarget)}>
      {children}
    </button>
  )
}

/** The properties as chips under the title, where a phone has no rail. */
function RecurrenceChips({ rec }: { rec: Recurrence }) {
  const t = rec.template
  const assignee = useMember(t.assignee_id)
  const epic = useReplica((s) => (t.epic_id ? s.view.epics[t.epic_id] : undefined))
  return (
    <>
      <button type="button" className="chip" data-menu="repeat" onClick={(e) => repeatOf(rec)(e.currentTarget)}>
        <Icon name="repeat" />
        <span>{rec.sentence}</span>
      </button>
      <PropButton kind="tz" rec={rec} className="chip">
        <Icon name="globe" />
        <span>{rec.tz}</span>
      </PropButton>
      <PropButton kind="assignee" rec={rec} className="chip">
        <AvById id={t.assignee_id} size="s16" />
        <span>{assignee ? assignee.short : 'Assignee'}</span>
      </PropButton>
      <PropButton kind="epic" rec={rec} className="chip">
        <Icon name="layers" />
        <span>{epic ? epic.name : 'Epic'}</span>
      </PropButton>
      <PropButton kind="complexity" rec={rec} className="chip">
        <Icon name="gauge" />
        <span>{t.complexity ? COMPLEXITY_LABEL[t.complexity] : 'Complexity'}</span>
      </PropButton>
      {t.labels.map((l) => (
        <PropButton key={l} kind="labels" rec={rec} className="chip">
          <span className="dot" />
          <span>{l}</span>
        </PropButton>
      ))}
      <PropButton kind="labels" rec={rec} className="chip">
        <Icon name="plus" />
        <span>Label</span>
      </PropButton>
    </>
  )
}

function RecurrenceRail({ rec }: { rec: Recurrence }) {
  const t = rec.template
  const assignee = useMember(t.assignee_id)
  const project = useReplica((s) => s.view.projects[rec.project_id])
  const epic = useReplica((s) => (t.epic_id ? s.view.epics[t.epic_id] : undefined))
  return (
    <aside className="props rail" aria-label="Properties">
      <RailSection title="Repeat">
        <button type="button" className="pick rec-rule" title="Change the rule" data-menu="repeat" onClick={(e) => repeatOf(rec)(e.currentTarget)}>
          <Icon name="repeat" size="sm" />
          <span>{rec.sentence}</span>
        </button>
        <PropButton kind="tz" rec={rec} className="pick" title="Time zone">
          <Icon name="globe" size="sm" />
          <span>{rec.tz}</span>
        </PropButton>
        <p className="rec-note">{EACH_COPY_NOTE}</p>
      </RailSection>
      <RailSection title="Properties">
        <PropButton kind="assignee" rec={rec} className={'pick' + (assignee ? '' : ' muted')} title="Change assignee">
          <AvById id={t.assignee_id} size="s16" />
          <span>{assignee ? assignee.name : 'No assignee'}</span>
        </PropButton>
        <PropButton kind="complexity" rec={rec} className={'pick' + (t.complexity ? '' : ' muted')} title="Change complexity">
          <Icon name="gauge" size="sm" />
          <span>{t.complexity ? COMPLEXITY_LABEL[t.complexity] : 'No complexity'}</span>
        </PropButton>
      </RailSection>
      <RailSection title="Labels">
        <div className="labels">
          {t.labels.map((l) => (
            <PropButton key={l} kind="labels" rec={rec} className="chip">
              <span className="dot" />
              <span>{l}</span>
            </PropButton>
          ))}
          <PropButton kind="labels" rec={rec} className="chip add-chip on" title="Add label">
            <Icon name="plus" />
            {!t.labels.length && <span>Add label</span>}
          </PropButton>
        </div>
      </RailSection>
      {project && (
        <RailSection title="Project">
          <Link className="pick" to={path.project(project.id)}>
            <ProjectIcon id={project.id} size="sm" />
            <span>{project.name}</span>
          </Link>
          <div className="rail-tree">
            <PropButton kind="epic" rec={rec} className={'pick' + (epic ? '' : ' muted')} title="Change epic">
              <Icon name="layers" size="sm" />
              <span>{epic ? epic.name + (epic.archived ? ' (archived)' : '') : 'No epic'}</span>
            </PropButton>
          </div>
        </RailSection>
      )}
      <button type="button" className="pick rail-pause" onClick={() => void setRecurrencePaused(rec.id, !rec.paused)}>
        <Icon name={rec.paused ? 'play' : 'pause'} size="sm" />
        <span>{rec.paused ? 'Resume recurring issue' : 'Pause recurring issue'}</span>
      </button>
    </aside>
  )
}

/** The periods not made yet: the queued ones, then the next few, as Daily will show them. */
function Upcoming({ rec, read }: { rec: Recurrence; read?: RecurrenceRead }) {
  const today = isoDay(new Date(useNow()))
  const key = read ? `${rec.id}|${rec.updated_at}|${read.next_at}|${read.queued}|${today}` : ''
  const found = useRead(key, () => (read ? loadUpcoming(rec, read, today) : Promise.resolve(undefined)))
  const queued = read?.queued ?? 0
  const head = rec.paused ? '' : `${queued ? `${queued} queued, then ` : ''}next ${UPCOMING_FUTURE} · ${rec.tz}`
  return (
    <section className="rec-sec" aria-label="Upcoming">
      <div className="rec-sec-h">
        <h2>Upcoming</h2>
        <span className="n">{head}</span>
      </div>
      {!rec.paused && read?.open_copy && queued > 0 && (
        <p className="rec-sec-note">
          {read.open_copy} is still open. Periods that pass before it closes wait here, and each becomes a copy as soon as the previous one closes.
        </p>
      )}
      {rec.paused ? (
        <div className="rec-none">
          <Icon name="pause" size="sm" />
          Paused: no copies are made.
        </div>
      ) : found?.length ? (
        found.map((o) => <UpcomingRow key={o.at} o={o} tz={rec.tz} today={today} />)
      ) : found ? (
        <div className="rec-none">{read?.ended ? 'The rule has ended: no more copies.' : 'Nothing in the next year.'}</div>
      ) : null}
    </section>
  )
}

function UpcomingRow({ o, tz, today }: { o: Occurrence; tz: string; today: string }) {
  const time = nextRows([o.at], tz)[0]!.time
  return (
    <div className={'rec-up' + (o.queued ? ' q' : '')}>
      <StatusIcon status="todo" />
      <span className="rec-up-t">{o.title}</span>
      <span className="rec-up-d">
        {dayTitle(o.day, today)} · {time}
      </span>
      <span className="rec-up-tag">{o.queued ? 'Queued' : ''}</span>
    </div>
  )
}

/** What it has made, newest first; a row opens the copy. */
function Copies({ copies }: { copies?: RecurrenceCopy[] }) {
  const today = isoDay(new Date(useNow()))
  return (
    <section className="rec-sec" aria-label="Copies">
      <div className="rec-sec-h">
        <h2>Copies</h2>
        {copies && <span className="n">{copies.length}</span>}
      </div>
      {copies?.length ? (
        copies.map((c) => (
          <Link key={c.key} className={'rec-cp' + (isClosed(c.status) ? ' closed' : '')} to={path.issue(c.key)}>
            <StatusIcon status={c.status} />
            <span className="rec-cp-k">{c.key}</span>
            <span className="rec-cp-t">{c.title}</span>
            <span className="rec-cp-d">{c.due_date ? `Due ${dayTitle(c.due_date, today)}` : ''}</span>
          </Link>
        ))
      ) : copies ? (
        <div className="rec-none">No copies yet.</div>
      ) : null}
    </section>
  )
}
