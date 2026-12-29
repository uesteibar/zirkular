import { useContext, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { Link } from 'react-router'
import { Icon } from '../ui/icons'
import { useUi } from '../ui/state'
import { statusInView } from '../views/board/columnInView'
import type { Status } from '../replica/types'
import { BarSlotsContext } from './barSlots'
import { OfflineSign } from './OfflineSign'

type Props = {
  crumbs: ReactNode
  right?: ReactNode
  /** Where the back arrow leads: always shown on a phone, in the bar of the window only with `backInBar`. */
  back?: string
  backInBar?: boolean
  /** A root tab: on a phone it gets the search button. */
  root?: boolean
}

/** The title of a page and its buttons: in the bar of the window, or on a phone in a row at the top of the page. */
export function Topbar(props: Props) {
  const bar = useContext(BarSlotsContext)
  if (!bar) return <PageRow {...props} />
  return (
    <>
      {bar.title &&
        createPortal(
          <>
            {props.backInBar && <Back to={props.back} />}
            <Crumbs>{props.crumbs}</Crumbs>
          </>,
          bar.title,
        )}
      {bar.actions && createPortal(props.right, bar.actions)}
    </>
  )
}

function Crumbs({ children }: { children: ReactNode }) {
  return (
    <nav className="crumb" aria-label="Breadcrumb">
      {children}
    </nav>
  )
}

function Back({ to }: { to?: string }) {
  if (!to) return null
  return (
    <Link className="back" to={to} aria-label="Back">
      <Icon name="arrow-left" />
    </Link>
  )
}

function PageRow({ crumbs, right, back, root }: Props) {
  return (
    <header className="top">
      <Back to={back} />
      <Crumbs>{crumbs}</Crumbs>
      <div className="right">
        <OfflineSign at="top" />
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
    <button className={'btn show-m' + (iconOnly ? ' icon-only-m' : '')} aria-label="New issue" data-act="new-issue" onClick={() => requestNewIssue(statusInView())} title="New issue (C)">
      <Icon name="plus" size="sm" />
      <span className="lbl">New issue</span>
    </button>
  )
}

/** Open the new-issue dialog, with a status when a board column asked for it and a project when a project lane did. */
export function requestNewIssue(status?: Status, project?: string) {
  useUi.getState().openNewIssue(status, project)
}
