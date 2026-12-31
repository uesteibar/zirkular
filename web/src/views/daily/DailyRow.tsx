import { useEffect, useRef, type MouseEvent, type PointerEvent } from 'react'
import { useNavigate } from 'react-router'
import { setDueDate } from '../../replica/actions'
import { pendingOnIssue, STATUS_LABEL } from '../../replica/select'
import { parentOf } from '../../replica/relations'
import { useReplica } from '../../replica/store'
import type { Issue, Status } from '../../replica/types'
import { path } from '../../shell/routes'
import { openDuePicker } from '../../ui/DueDatePicker'
import { dueLabel, dueOf, isClosed, isOverdue, type Due } from '../../ui/dueDate'
import { Icon, StatusIcon } from '../../ui/icons'
import { openMenu, type MenuItem } from '../../ui/menu'
import { AvById, useMember } from '../../ui/people'
import { ProjectIcon } from '../../ui/ProjectIcon'
import { reducedMotion } from '../../ui/state'
import { useNow } from '../../ui/time'
import { ActivityMark } from '../AgentActivity'
import { ClaimDot } from '../Claim'
import { dueTip } from '../DueChip'
import { MenuButton, PausedMark, WaitingMark } from '../IssueRow'
import { ParentCrumb, RelationMarks } from '../issue/RelationMarks'
import { addDays, nextMonday } from './days'

/** Where rows answer to swipes and the calendar button is always shown: touch screens and narrow windows. */
export const TOUCH_QUERY = '(hover:none) and (pointer:coarse), (max-width:760px)'
const EASE = 'cubic-bezier(.22,1,.36,1)'
/** The circle fills first, then the row folds away. */
const FILL_MS = 300
const FOLD_MS = 220
/** A row follows a swipe this far at most; past the threshold, letting go acts. */
const SWIPE_MAX_PX = 140
const SWIPE_ACT_PX = 70
const CLICK_SLOP_PX = 6
/** The row springs back before it is marked done, so the fold starts from rest. */
const SWIPE_DONE_DELAY_MS = 120

const DUE_CHOICE = { today: 'today', tomorrow: 'tomorrow', monday: 'monday', pick: 'pick', none: 'none' } as const

/** The due-date shortcuts of a Daily row, as a menu from the calendar button or a sheet after a left swipe. */
export function openDayMenu(issue: Issue, today: string, anchor: Element) {
  const days: Record<string, string> = {
    [DUE_CHOICE.today]: today,
    [DUE_CHOICE.tomorrow]: addDays(today, 1),
    [DUE_CHOICE.monday]: nextMonday(today),
  }
  const now = new Date()
  const items: MenuItem[] = [
    { id: DUE_CHOICE.today, label: 'Today', lead: <Icon name="calendar" size="sm" />, note: dueLabel(days.today!, now) },
    { id: DUE_CHOICE.tomorrow, label: 'Tomorrow', lead: <Icon name="sun" size="sm" />, note: dueLabel(days.tomorrow!, now) },
    { id: DUE_CHOICE.monday, label: 'Next Monday', lead: <Icon name="calendar-days" size="sm" />, note: dueLabel(days.monday!, now) },
    { id: DUE_CHOICE.pick, label: 'Pick date…', lead: <Icon name="calendar-search" size="sm" /> },
    { id: DUE_CHOICE.none, label: 'No due date', lead: <Icon name="calendar-x" size="sm" />, divided: true },
  ]
  const due = dueOf(issue)
  const current = Object.keys(days).find((id) => days[id] === due?.day)
  openMenu(anchor, {
    sig: 'daily-due-' + issue.key,
    kind: 'pick',
    title: 'Due date',
    items,
    search: false,
    selected: () => (current ? [current] : []),
    onPick: (id) => {
      if (id === DUE_CHOICE.pick) openDuePicker(issue.key, anchor)
      // Another day keeps the time.
      else void setDueDate(issue.key, id === DUE_CHOICE.none ? null : { day: days[id]!, time: due?.time ?? null })
    },
  })
}

/** What a row says of its due date: the time, and the day too once that lies behind. Null when the page says it all. */
function rowDue(issue: Issue, due: Due | null, today: string, now: Date): string | null {
  if (!due) return null
  return due.day < today && !isClosed(issue.status) ? dueLabel(due, now) : due.time
}

type Props = {
  issue: Issue
  today: string
  /** The status the row is leaving for: its circle shows it, then the row folds and `onGone` drops it. */
  leaving: Status | null
  onToggle: (issue: Issue) => void
  onGone: (key: string) => void
  /** Grouped by project, the group already names it. */
  hideProject: boolean
  hideEpic?: boolean
}

/**
 * A row of the Daily layout: the list row's anatomy, with the status circle as a checkbox and a button for the
 * due date. A due time stands before the assignee. On touch a swipe right marks it done and a swipe left offers new days.
 */
export function DailyRow({ issue, today, leaving, onToggle, onGone, hideProject, hideEpic }: Props) {
  const navigate = useNavigate()
  const waiting = useReplica((s) => pendingOnIssue(s.view, issue.key).length > 0)
  const epic = useReplica((s) => (issue.epic_id ? s.view.epics[issue.epic_id] : undefined))
  const project = useReplica((s) => s.view.projects[issue.project_id])
  const parentShown = useReplica((s) => {
    const parent = parentOf(s.view, issue.key)
    return parent !== null && s.view.issues[parent] !== undefined
  })
  const assignee = useMember(issue.assignee_id)
  const wrap = useRef<HTMLDivElement>(null)
  const row = useRef<HTMLDivElement>(null)
  const drag = useRef<{ x: number; dx: number; id: number } | null>(null)
  const swiped = useRef(false)
  // The clock ticks, so a time turns late by itself when its minute passes.
  const now = new Date(useNow())
  const due = dueOf(issue)
  const dueText = rowDue(issue, due, today, now)
  const late = isOverdue(issue, now) ? ' late' : ''
  const closed = isClosed(issue.status)
  // On a phone the line above the title names the parent, the project and when it is due. Without any, the row is one line.
  const projectName = hideProject ? undefined : project?.name
  const subLine = parentShown || projectName !== undefined || dueText !== null

  useEffect(() => {
    if (!leaving) return
    const el = wrap.current
    if (!el || reducedMotion()) return onGone(issue.key)
    let fold: Animation | undefined
    const t = setTimeout(() => {
      // The first row takes the gap under the timed rows with it, so the next one does not jump when it is gone.
      const next = el.previousElementSibling ? null : el.nextElementSibling
      const gap = next ? getComputedStyle(next).marginTop : '0px'
      fold = el.animate(
        [
          { height: `${el.offsetHeight}px`, marginBottom: '0px', opacity: 1 },
          { height: '0px', marginBottom: `-${gap}`, opacity: 0 },
        ],
        { duration: FOLD_MS, easing: EASE, fill: 'forwards' },
      )
      fold.onfinish = () => onGone(issue.key)
    }, FILL_MS)
    return () => {
      clearTimeout(t)
      fold?.cancel()
    }
  }, [leaving, issue.key, onGone])

  const toggle = (e: MouseEvent) => {
    e.preventDefault()
    e.stopPropagation()
    onToggle(issue)
  }
  const shown = leaving ?? issue.status
  const label = closed ? 'Mark not done' : 'Mark done'

  const reveal = (dx: number) => {
    const el = row.current
    const bg = wrap.current
    if (!el || !bg) return
    el.style.transition = 'none'
    el.style.transform = `translateX(${Math.max(-SWIPE_MAX_PX, Math.min(SWIPE_MAX_PX, dx))}px)`
    bg.dataset.swipe = dx > 0 ? 'right' : 'left'
  }
  const settle = () => {
    const el = row.current
    if (!el) return
    el.style.transition = ''
    el.style.transform = ''
  }
  // A swipe may start on the row's buttons: a left swipe starts at the right edge, where they sit.
  // Once it moves, the row captures the pointer, so the button's click goes to the row and is dropped.
  const onDown = (e: PointerEvent<HTMLDivElement>) => {
    if (leaving || e.button !== 0 || (e.target as Element).closest('.ck, a') || !matchMedia(TOUCH_QUERY).matches) return
    drag.current = { x: e.clientX, dx: 0, id: e.pointerId }
    swiped.current = false
  }
  const onMove = (e: PointerEvent<HTMLDivElement>) => {
    const d = drag.current
    if (!d || d.id !== e.pointerId) return
    d.dx = e.clientX - d.x
    if (Math.abs(d.dx) <= CLICK_SLOP_PX) return
    if (!swiped.current) e.currentTarget.setPointerCapture(e.pointerId)
    swiped.current = true
    reveal(d.dx)
  }
  const onUp = () => {
    const d = drag.current
    drag.current = null
    if (!d) return
    settle()
    if (d.dx > SWIPE_ACT_PX) setTimeout(() => onToggle(issue), SWIPE_DONE_DELAY_MS)
    else if (d.dx < -SWIPE_ACT_PX && row.current) openDayMenu(issue, today, row.current)
  }

  return (
    <div ref={wrap} className={'drow' + (closed ? ' closed' : '') + (due?.time ? ' timed' : '')} data-k={issue.key}>
      <div className="swbg l" aria-hidden>
        <Icon name="check" />
      </div>
      <div className="swbg r" aria-hidden>
        <Icon name="calendar" />
      </div>
      <div
        ref={row}
        className={'row daily-row' + (subLine ? ' has-sub' : '')}
        role="link"
        aria-label={issue.recurrence_id ? `${issue.title}. Recurring` : issue.title}
        tabIndex={-1}
        data-key={issue.key}
        onPointerDown={onDown}
        onPointerMove={onMove}
        onPointerUp={onUp}
        onPointerCancel={() => {
          drag.current = null
          settle()
        }}
        onClick={(e) => {
          if (swiped.current) {
            swiped.current = false
            return
          }
          if (!(e.target as Element).closest('a')) void navigate(path.issue(issue.key))
        }}
      >
        {subLine && (
          /* On a phone the chips do not fit: the parent, the project and when it is due form the line above the title. */
          <span className="d-line">
            <ParentCrumb issueKey={issue.key} />
            {projectName !== undefined && <span className="d-sub">{projectName}</span>}
            {dueText && <span className={'d-sub d-due' + late}>{dueText}</span>}
          </span>
        )}
        <button
          className={'hit st-btn ck' + (leaving ? ' ck-pop' : '')}
          data-menu="status"
          title={label}
          aria-label={`${STATUS_LABEL[shown]}. ${label}`}
          aria-pressed={closed}
          onClick={toggle}
        >
          <StatusIcon status={shown} />
        </button>
        <span className="r-title">
          <span className="r-text">{issue.title}</span>
          {issue.recurrence_id && <Icon name="repeat" className="d-rep" />}
          <ParentCrumb issueKey={issue.key} />
          {issue.paused_by && <PausedMark issue={issue} />}
          <ActivityMark issue={issue} />
          {waiting && <WaitingMark issueKey={issue.key} />}
          <RelationMarks issueKey={issue.key} />
        </span>
        <span className="r-meta">
          {/* Before the chips, so its empty place at rest is not a hole between them and the time. */}
          <MenuButton kind="labels" issueKey={issue.key} className="chip add-chip" title="Add label (L)" label="Add label">
            <Icon name="plus" />
          </MenuButton>
          {!hideProject && project && (
            <span className="chip proj-chip">
              <ProjectIcon id={project.id} size="sm" />
              <span>{project.name}</span>
            </span>
          )}
          {epic && !hideEpic && (
            <MenuButton kind="epic" issueKey={issue.key} className="chip" title="Epic (E)">
              <Icon name="layers" />
              <span>
                {epic.name}
                {epic.archived && ' (archived)'}
              </span>
            </MenuButton>
          )}
          {issue.labels.map((l) => (
            <MenuButton key={l} kind="labels" issueKey={issue.key} className="chip" title="Labels (L)">
              <span className="dot" />
              <span>{l}</span>
            </MenuButton>
          ))}
          {due && dueText && (
            <button
              type="button"
              className={'d-due' + late}
              data-menu="due"
              title={dueTip(issue, due, now)}
              aria-label={`${dueTip(issue, due, now)}. Change`}
              onClick={(e) => {
                e.preventDefault()
                e.stopPropagation()
                openDuePicker(issue.key, e.currentTarget)
              }}
            >
              {dueText}
            </button>
          )}
        </span>
        <MenuButton
          kind="assignee"
          issueKey={issue.key}
          className="hit av-btn"
          title={(assignee ? 'Assignee: ' + assignee.name : 'Assign') + ' (A)'}
          label={assignee ? `Assignee: ${assignee.name}. Change` : 'Assign'}
        >
          <AvById id={issue.assignee_id} />
          <ClaimDot issue={issue} />
        </MenuButton>
        <button
          className="calbtn"
          data-menu="due"
          aria-label="Change due date"
          data-tip="Change due date"
          onClick={(e) => {
            e.preventDefault()
            e.stopPropagation()
            openDayMenu(issue, today, e.currentTarget)
          }}
        >
          <Icon name="calendar" />
        </button>
      </div>
    </div>
  )
}
