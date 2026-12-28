import { useCallback, useEffect, useMemo, useState } from 'react'
import { useShallow } from 'zustand/react/shallow'
import { putBack, standing, updateIssue } from '../../replica/actions'
import { projectsPersonalFirst } from '../../replica/personal'
import { STATUS_LABEL } from '../../replica/select'
import { useReplica } from '../../replica/store'
import type { Issue, Status } from '../../replica/types'
import { useSession } from '../../session'
import { useDuePicker } from '../../ui/DueDatePicker'
import { isoDay } from '../../ui/dueDate'
import { Chevron, Icon, StatusIcon } from '../../ui/icons'
import { useMenu } from '../../ui/menu'
import { ProjectIcon } from '../../ui/ProjectIcon'
import { isProjectPage, useUi } from '../../ui/state'
import { useNow } from '../../ui/time'
import { showUndo } from '../../ui/toast'
import { pageKeysBlocked } from '../keyGuard'
import type { PageDisplay } from '../saved/usePage'
import { DailyRow } from './DailyRow'
import { DayStrip } from './DayStrip'
import { addDays, ALL_GROUP, dayIssues, dayTitle, groupDaily, mondayOf, openWork, statusBeforeDone, type DailyGroup } from './days'
import { isUpcoming, upcomingIssues } from './upcoming'
import { UpcomingRow } from './UpcomingRow'
import { rangesToAsk, useOccurrences, type DayRange } from './useOccurrences'

const KEY_PREV = 'ArrowLeft'
const KEY_NEXT = 'ArrowRight'
const KEY_TODAY = 't'
const OVERDUE = 'overdue'

type Props = {
  issues: Issue[]
  display: PageDisplay
  /**
   * The copies recurring issues will make, shown on their days: `project` narrows what is asked for, and `narrow`
   * keeps what the page lists, the same scope and filters as its issues, read on each copy's template.
   */
  upcoming: { project?: string; narrow: (issues: Issue[]) => Issue[] }
}

const DAY_KEYS = [KEY_PREV, KEY_NEXT, KEY_TODAY]
const withModifier = (e: KeyboardEvent) => e.metaKey || e.ctrlKey || e.altKey || e.shiftKey

/** Whether a key pressed on `target` belongs to a field, a menu or a dialog. */
function keysTaken(target: HTMLElement | null): boolean {
  const { newIssue, palette, connect } = useUi.getState()
  const menuOpen = !!useMenu.getState().menu || !!useDuePicker.getState().open
  return pageKeysBlocked(target, { menuOpen, dialogOpen: !!(newIssue || palette || connect) })
}

/** The arrows step through the days, and a key leads back to today. */
function useDayKeys(step: (days: number) => void, pick: (day: null) => void) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (!DAY_KEYS.includes(e.key) || e.repeat || e.defaultPrevented || withModifier(e) || keysTaken(e.target as HTMLElement | null)) return
      e.preventDefault()
      if (e.key === KEY_TODAY) pick(null)
      else step(e.key === KEY_NEXT ? 1 : -1)
    }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [step, pick])
}

/** Completed is folded until opened, unless a filter asks for Done by name. */
function useCompleted(asked: boolean): [open: boolean, toggle: () => void] {
  const [pressed, setPressed] = useState<boolean | null>(null)
  const open = pressed ?? asked
  return [open, () => setPressed(!open)]
}

/**
 * The Daily layout: one day's issues under a week strip that opens into the month. Today also lists what is
 * overdue; the day's done issues fold into Completed when done issues are shown. Undated issues never show.
 */
export function Daily({ issues: real, display, upcoming }: Props) {
  const { scope, settings, doneAsked } = display
  const now = useNow()
  const today = isoDay(new Date(now))
  // No pick follows today, so an open page rolls over at midnight.
  const [picked, setPicked] = useState<string | null>(null)
  const day = picked ?? today
  const todayAsked = useUi((s) => s.todayAsked)
  useEffect(() => setPicked(null), [todayAsked])
  const by = settings.daily_group
  const showDone = settings.done || doneAsked
  const [completedOpen, toggleCompleted] = useCompleted(doneAsked)
  // Rows on their way out keep their place, as they were, until they have folded.
  const [leaving, setLeaving] = useState<Record<string, { was: Issue; to: Status }>>({})
  const me = useSession((s) => s.member!.id)
  const projectOrder = useReplica(useShallow((s) => projectsPersonalFirst(s.view, me).map((p) => p.id)))

  const [strip, setStrip] = useState<DayRange>(() => ({ from: mondayOf(day), to: addDays(mondayOf(day), 6) }))
  const onShown = useCallback((from: string, to: string) => setStrip((r) => (r.from === from && r.to === to ? r : { from, to })), [])
  const ranges = useMemo(() => rangesToAsk(strip, day), [strip, day])
  const occurrences = useOccurrences(ranges, upcoming.project, today)
  const recurrences = useReplica((s) => s.view.recurrences)
  const everyIssue = useReplica((s) => s.view.issues)
  const future = useMemo(() => upcomingIssues(occurrences, { recurrences, issues: everyIssue }), [occurrences, recurrences, everyIssue])
  const shownFuture = upcoming.narrow(future)
  const issues = useMemo(() => (shownFuture.length ? [...real, ...shownFuture] : real), [real, shownFuture])

  const pick = useCallback((d: string) => setPicked(d === isoDay(new Date()) ? null : d), [])
  const step = useCallback((n: number) => setPicked((p) => addDays(p ?? isoDay(new Date()), n)), [])

  useEffect(() => {
    useUi.getState().setDailyDay(day)
  }, [day])
  useEffect(() => () => useUi.getState().setDailyDay(null), [])

  useDayKeys(step, setPicked)

  const shown = useMemo(() => (Object.keys(leaving).length ? issues.map((i) => leaving[i.key]?.was ?? i) : issues), [issues, leaving])
  const list = useMemo(() => dayIssues(shown, day, today, projectOrder), [shown, day, today, projectOrder])
  const work = useMemo(() => openWork(issues, today), [issues, today])
  const groups = useMemo(() => groupDaily(list.open, by, projectOrder), [list.open, by, projectOrder])

  const toggle = useCallback((issue: Issue) => {
    const key = issue.key
    const from = standing(key) ?? { status: issue.status }
    const to: Status = from.status === 'done' ? statusBeforeDone(useReplica.getState().view.history[key] ?? []) : 'done'
    const sent = updateIssue(key, { status: to })
    // A write shows at once. A move that did not show was refused (an agent's issue) or taken over to ask first
    // (a parent with open sub-issues, a note for Waiting): the row stays where it is.
    if (useReplica.getState().view.issues[key]?.status !== to) return
    setLeaving((l) => ({ ...l, [key]: { was: issue, to } }))
    showUndo(to === 'done' ? `Done · ${key}` : `${STATUS_LABEL[to]} · ${key}`, 'check', { sent, undo: () => putBack(key, from) })
  }, [])
  const gone = useCallback((key: string) => {
    setLeaving((l) => {
      const { [key]: _, ...rest } = l
      return rest
    })
  }, [])

  const rows = (items: Issue[], hideProject: boolean) =>
    items.map((i) =>
      isUpcoming(i) ? (
        <UpcomingRow key={i.key} issue={i} today={today} hideProject={hideProject} />
      ) : (
        <DailyRow
          key={i.key}
          issue={i}
          today={today}
          leaving={leaving[i.key]?.to ?? null}
          onToggle={toggle}
          onGone={gone}
          hideProject={hideProject}
        />
      ),
    )
  // The project chip says nothing on a project page, or under its own project's header.
  const oneProject = isProjectPage(scope)
  const byProject = oneProject || by === 'project'
  const nothing = !list.overdue.length && !list.open.length

  return (
    <>
      <DayStrip day={day} today={today} work={work} onPick={pick} onShown={onShown} />
      <div className="daily-list" id="list">
        <div className="daily-col">
          {list.overdue.length > 0 && (
            <section className="dgroup" data-group={OVERDUE}>
              <div className="group-h">
                <span className="group-fold">
                  <Icon name="calendar-x" size="sm" />
                  Overdue <span className="n">{list.overdue.length}</span>
                </span>
              </div>
              <div className="drows">{rows(list.overdue, oneProject)}</div>
            </section>
          )}
          {groups.map((g) => (
            <section className="dgroup" key={g.id} data-group={g.id}>
              <GroupHeader group={g} by={by} dayName={dayTitle(day, today)} afterOverdue={list.overdue.length > 0} />
              <div className="drows">{rows(g.issues, byProject)}</div>
            </section>
          ))}
          {nothing && <NothingDue day={day} today={today} />}
          {showDone && list.done.length > 0 && (
            <section className="dgroup" data-group="completed">
              <div className="group-h">
                <button className="group-fold" aria-expanded={completedOpen} onClick={toggleCompleted}>
                  <Chevron open={completedOpen} small />
                  <StatusIcon status="done" />
                  Completed <span className="n">{list.done.length}</span>
                </button>
              </div>
              {completedOpen && <div className="drows">{rows(list.done, oneProject)}</div>}
            </section>
          )}
        </div>
      </div>
    </>
  )
}

function GroupHeader({ group, by, dayName, afterOverdue }: { group: DailyGroup; by: string; dayName: string; afterOverdue: boolean }) {
  const project = useReplica((s) => (by === 'project' ? s.view.projects[group.id] : undefined))
  // Ungrouped, the day's own issues need a name only when Overdue sits above them.
  if (group.id === ALL_GROUP && !afterOverdue) return null
  const n = <span className="n">{group.issues.length}</span>
  return (
    <div className="group-h">
      <span className="group-fold">
        {group.id === ALL_GROUP ? (
          <>
            <Icon name="calendar" size="sm" />
            {dayName} {n}
          </>
        ) : project ? (
          <>
            <ProjectIcon id={project.id} size="sm" />
            {project.name} {n}
          </>
        ) : (
          <>
            <StatusIcon status={group.id as Status} />
            {STATUS_LABEL[group.id as Status]} {n}
          </>
        )}
      </span>
    </div>
  )
}

function NothingDue({ day, today }: { day: string; today: string }) {
  const name = dayTitle(day, today)
  const relative = [addDays(today, -1), today, addDays(today, 1)].includes(day)
  return (
    <div className="empty daily-empty">
      <div>
        <Icon name="calendar-check" />
        <h2>{relative ? `Nothing due ${name.toLowerCase()}` : `Nothing due on ${name}`}</h2>
        <p>Issues with this due date show here. New issue sets it for you.</p>
      </div>
    </div>
  )
}
