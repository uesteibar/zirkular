import { useShallow } from 'zustand/react/shallow'
import { issuesOf } from '../replica/select'
import { useReplica } from '../replica/store'
import type { Issue } from '../replica/types'
import { useSession } from '../session'
import { NewIssueButton, Topbar } from '../shell/Topbar'
import { ALL_PAGE, useLayout, useUi } from '../ui/state'
import { Board } from './board/Board'
import { Daily } from './daily/Daily'
import { ALL_SCOPE, laneDefs } from './board/lanes'
import { applyFilters, NO_FILTERS, useFilters, usePageSubIssues } from './filters'
import { useFlash } from './flash'
import { EmptyList, GroupedIssues } from './IssueRow'
import { DisplayButton, FilterButton, FilterChips } from './ViewControls'

/** Every project in one board or list, the projects as lanes (board) or groups (list). */
export function AllProjects() {
  const me = useSession((s) => s.member!.id)
  const layout = useLayout(ALL_PAGE)
  const by = useUi((s) => s.groupByAll)
  const view = useReplica((s) => s.view)
  const everyIssue = useReplica(useShallow((s) => issuesOf(s.view)))
  const selected = useFilters((s) => s.byProject[ALL_SCOPE] ?? NO_FILTERS)
  const pageSubIssues = usePageSubIssues()
  useFlash()
  // The page's filters, for its issues and for the copies recurring issues will make.
  const narrow = (list: Issue[]) => pageSubIssues(applyFilters(list, selected))
  const issues = narrow(everyIssue)
  const viewHead = (
    <>
      <div className="view-head">
        <div className="view-ctl">
          <FilterButton scope={ALL_SCOPE} noEpics />
          <DisplayButton scope={ALL_SCOPE} page={ALL_PAGE} onEpic />
        </div>
      </div>
      <FilterChips scope={ALL_SCOPE} noEpics />
    </>
  )
  const topbar = <Topbar crumbs={<b>All projects</b>} right={<NewIssueButton iconOnly />} root />
  if (layout === 'board')
    return (
      <>
        {topbar}
        <div className="content boardc">
          {viewHead}
          {issues.length ? <Board scope={ALL_SCOPE} issues={issues} by={by} hideEpic={false} /> : <EmptyList />}
        </div>
      </>
    )
  if (layout === 'daily')
    return (
      <>
        {topbar}
        <div className="content dailyc">
          {viewHead}
          <Daily issues={issues} scope={ALL_SCOPE} page={ALL_PAGE} upcoming={{ narrow }} />
        </div>
      </>
    )
  return (
    <>
      {topbar}
      <div className="content" id="list">
        {viewHead}
        <GroupedIssues issues={issues} scope={ALL_SCOPE} lanes={laneDefs(view, undefined, issues, 'project', me)} />
      </div>
    </>
  )
}
