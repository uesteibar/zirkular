import type { ReactNode } from 'react'
import type { Issue } from '../replica/types'
import { Board } from './board/Board'
import { Daily } from './daily/Daily'
import { EmptyList, GroupedIssues } from './IssueRow'
import type { Page } from './saved/usePage'

/** The issues of one project, or with no `projectId` of all of them, in the page's layout and under its `head`. */
export function IssueLayouts({ page, projectId, every, head }: { page: Page; projectId?: string; /** Before the page's filters. */ every: Issue[]; head: ReactNode }) {
  const { display, narrow, filters } = page
  const issues = narrow(every)
  const common = { issues, display, projectId }
  if (display.settings.layout === 'daily')
    return (
      <div className="content dailyc">
        {head}
        <Daily issues={issues} display={display} upcoming={{ project: projectId, narrow }} />
      </div>
    )
  const empty = !issues.length && <EmptyList filtered={filters.length > 0} />
  if (display.settings.layout === 'board')
    return (
      <div className="content boardc">
        {head}
        {empty || <Board {...common} />}
      </div>
    )
  return (
    <div className="content" id="list">
      {head}
      {empty || <GroupedIssues {...common} />}
    </div>
  )
}
