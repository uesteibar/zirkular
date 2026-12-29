import { api } from '../../api'
import { createIssue, moveIssue, updateIssue } from '../../replica/actions'
import { byRank, issuesOf } from '../../replica/select'
import { receiveAnswer, useReplica } from '../../replica/store'
import type { Status } from '../../replica/types'
import { copyText } from '../../ui/clipboard'
import { isMobile } from '../../ui/state'
import { showToast } from '../../ui/toast'
import { goTo } from '../navigator'
import { suggestKey, validKey } from '../projectKey'
import { path } from '../routes'
import { endSteps, keep } from './device'
import { at, first, startPage, type Opens, type SetUp, type Way } from './rules'
import { setUpNow, type SetUpNow } from './useSetUp'
import { finishSteps } from '../useGetStarted'

const FALLBACK_KEYS = ['WORK', 'FIRST', 'MAIN']

/** A board that opens draws its columns a moment later. */
const DRAWN_WITHIN_MS = 4_000

function showColumn(status: Status, until: number) {
  const column = document.querySelector(`.kcell[data-status="${status}"]`)
  if (column) column.scrollIntoView({ inline: 'center', block: 'nearest' })
  else if (Date.now() < until) requestAnimationFrame(() => showColumn(status, until))
}

/** A phone shows one column: the one with the issue that is next, or the Done column once the steps are at their end. */
const columnOf = (s: SetUp): Status => (at(s) === 'end' ? 'done' : (first(s)?.status ?? 'backlog'))

export function openBoard(s: SetUp) {
  goTo(s.project ? path.project(s.project.id) : path.projects)
  if (isMobile() && s.project) requestAnimationFrame(() => showColumn(columnOf(s), Date.now() + DRAWN_WITHIN_MS))
}

/** The steps reach their end while the board is on the screen of a phone: its Done column, where they were finished, shows. */
export function showDoneColumn(s: SetUp) {
  if (isMobile() && s.project && window.location.pathname === path.project(s.project.id)) {
    requestAnimationFrame(() => showColumn('done', Date.now() + DRAWN_WITHIN_MS))
  }
}

/** At the end, closing the page is the end of the steps, as with "Done". */
const closed = (part: { shut: true; folded?: true }) => (setUpNow()?.where === 'end' ? closeSteps() : keep(part))
/** Skip and Close, on a phone: as the Hide of a computer, so a window made wide has the card. */
export const dismissPage = () => closed({ shut: true, folded: true })
export const showPage = () => keep({ shut: false })
/** On the way to something else, the page of a phone is behind them. A person without one gets no record. */
export function leavePage() {
  if (setUpNow()?.place === 'page') closed({ shut: true })
}

/** What a click on a row of the steps does. */
export function openRow({ s }: SetUpNow, opens: Opens) {
  if (opens.what === 'panel') keep({ folded: false })
  else if (opens.what === 'board') openBoard(s)
  else if (opens.what === 'issue') goTo(path.issue(opens.id))
  else goTo(path.decisions(opens.id))
}

/** The line that brings an agent in, for its chat. */
export const lineFor = (code: string, way: Way | null) =>
  `Set me up on Zirkular: read ${startPage(window.location.origin, code, way)} and do what it says.`

export async function copyLine(line: string): Promise<boolean> {
  const ok = await copyText(line)
  if (!ok) showToast('Copy failed', 'x')
  return ok
}

/** Letters for the keys of its issues. The person is not asked: a name of one letter or of another script gets a plain word. */
function keyFor(name: string): string {
  const taken = new Set(Object.values(useReplica.getState().view.projects).map((p) => p.key))
  const suggested = suggestKey(name.normalize('NFD').replace(/\p{M}/gu, ''))
  return [suggested, ...FALLBACK_KEYS].find((key) => validKey(key) && !taken.has(key)) ?? suggested
}

/** The first project, and its board behind the panel. False when the server did not take it. */
export async function nameProject(name: string): Promise<boolean> {
  try {
    const { project, events } = await api.createProject({ name, key: keyFor(name) })
    receiveAnswer(events)
    goTo(path.project(project.id))
    return true
  } catch {
    return false
  }
}

let adding: Promise<unknown> = Promise.resolve()

/** Adds one issue under the ones before it, in the order they were written. False when it was not made. */
export function addIssue(project: string, title: string): Promise<boolean> {
  const added = adding.then(async () => {
    const last = issuesOf(useReplica.getState().view).filter((i) => i.project_id === project && i.status === 'backlog').sort(byRank).at(-1)
    const key = await createIssue({ project_id: project, title, status: 'backlog' })
    if (key && last) await moveIssue(key, { status: 'backlog', after: last.key })
    return !!key
  })
  adding = added.catch(() => {})
  return added
}

/** The step says what happens next, so the app does not. */
export async function giveIssues({ written, agent }: SetUp): Promise<void> {
  for (const { key } of written) if (!(await updateIssue(key, { assignee_id: agent!.id }, null, { quiet: true }))) return
}

/** The four steps are done and read. Closed at their end, the board shows the Done column the steps finished in. */
export function closeSteps() {
  const now = setUpNow()
  finishSteps()
  endSteps()
  if (now) showDoneColumn(now.s)
}
