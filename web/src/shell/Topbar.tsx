import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { Icon } from '../ui/icons'
import { useUi } from '../ui/state'
import type { Status } from '../replica/types'
import { WorkspacePill } from './WorkspaceSwitcher'

type Props = { crumbs: ReactNode; right?: ReactNode; back?: string; /** A root tab: on a phone it gets the workspace and the search button. */ root?: boolean }

export function Topbar({ crumbs, right, back, root }: Props) {
  return (
    <header className={'top' + (root ? ' root' : '')}>
      {root && <WorkspacePill />}
      {back && (
        <Link className="back" to={back} aria-label="Back">
          <Icon name="arrow-left" />
        </Link>
      )}
      <nav className="crumb" aria-label="Breadcrumb">
        {crumbs}
      </nav>
      <div className="right">
        {right}
        {root && (
          <button className="icon-btn show-m" aria-label="Search" onClick={() => useUi.getState().setPalette(true)}>
            <Icon name="search" />
          </button>
        )}
      </div>
    </header>
  )
}

export const Sep = () => <span className="sep hide-m">›</span>

/** The sidebar `+` creates issues on a desktop; this is the labeled way in on a phone, where there is no sidebar. */
export function NewIssueButton({ iconOnly = false }: { /** On a phone, a bar that is already full keeps just the plus. */ iconOnly?: boolean }) {
  return (
    <button className={'btn show-m' + (iconOnly ? ' icon-only-m' : '')} aria-label="New issue" data-act="new-issue" onClick={() => requestNewIssue()} title="New issue (C)">
      <Icon name="plus" size="sm" />
      <span className="lbl">New issue</span>
    </button>
  )
}

/** Open the new-issue dialog, with a status when a board column asked for it and a project when a project lane did. */
export function requestNewIssue(status?: Status, project?: string) {
  useUi.getState().openNewIssue(status, project)
}
