import { useShallow } from 'zustand/react/shallow'
import { issuesOf } from '../replica/select'
import { useReplica } from '../replica/store'
import { NewIssueButton, Topbar } from '../shell/Topbar'
import { ALL_PAGE } from '../ui/state'
import { useFlash } from './flash'
import { IssueLayouts } from './IssueLayouts'
import { targetOf, usePage } from './saved/usePage'
import { useUnsaved, ViewBar } from './saved/ViewBar'
import { DisplayButton, FilterButton } from './ViewControls'

const AT = { projectId: ALL_PAGE, viewId: null }

/** Every project in one board or list, the projects as lanes (board) or groups (list). */
export function AllProjects() {
  const page = usePage(AT)
  const every = useReplica(useShallow((s) => issuesOf(s.view)))
  const filtered = useUnsaved(AT, page.filters)
  useFlash()
  const head = (
    <>
      <div className="view-head">
        <div className="view-ctl">
          <FilterButton target={targetOf(AT)} count={page.filters.length} />
          <DisplayButton display={page.display} />
        </div>
      </div>
      {filtered && <ViewBar page={AT} filters={page.filters} />}
    </>
  )
  return (
    <>
      <Topbar crumbs={<b>All projects</b>} right={<NewIssueButton iconOnly />} root />
      <IssueLayouts page={page} every={every} head={head} />
    </>
  )
}
