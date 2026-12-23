import { useEffect, useId, useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { openBlockers, progress } from '../../replica/relations'
import { STATUS_LABEL } from '../../replica/select'
import { showHistory, useReplica } from '../../replica/store'
import type { AgentRequest } from '../../replica/types'
import { path } from '../../shell/routes'
import { Icon, StatusIcon } from '../../ui/icons'
import { ProjectIcon } from '../../ui/ProjectIcon'
import { useMember } from '../../ui/people'
import { typing } from './flow'
import { descriptionHead, latestActivity } from './issueFacts'
import { When } from './parts'

/** I toggles the issue line, O opens the issue. */
const ISSUE_TOGGLE_KEY = 'i'
const ISSUE_OPEN_KEY = 'o'
/** `g i` is the app's "go to inbox"; an I right after G belongs to it. */
const GO_KEY = 'g'
const GO_WINDOW_MS = 1000
const DESCRIPTION_MAX = 240

const clip = (s: string, n: number) => (s.length > n ? s.slice(0, n - 1) + '…' : s)

function useIssueKeys(enabled: boolean, toggle: () => void, open: () => void) {
  const ref = useRef({ toggle, open })
  ref.current = { toggle, open }
  useEffect(() => {
    if (!enabled) return
    let goAt = -Infinity
    const onKey = (e: KeyboardEvent) => {
      if (e.metaKey || e.ctrlKey || e.altKey || e.repeat || typing(e.target) || document.querySelector('.rq-viewer')) return
      const k = e.key.toLowerCase()
      if (k === GO_KEY) {
        goAt = e.timeStamp
        return
      }
      const chord = e.timeStamp - goAt < GO_WINDOW_MS
      goAt = -Infinity
      if (k === ISSUE_TOGGLE_KEY && !chord) {
        e.preventDefault()
        ref.current.toggle()
      } else if (k === ISSUE_OPEN_KEY && !chord) {
        e.preventDefault()
        ref.current.open()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [enabled])
}

function Facts({ r, keys }: { r: AgentRequest; keys: boolean }) {
  const key = r.issue_key
  const view = useReplica((s) => s.view)
  const issue = view.issues[key]
  const history = view.history[key]
  const activity = history ? latestActivity(history, r.id) : null
  const assignee = useMember(issue?.assignee_id)
  const actor = useMember(activity?.actor)
  if (!issue) return null
  const project = view.projects[issue.project_id]?.name
  const epic = issue.epic_id ? view.epics[issue.epic_id]?.name : undefined
  const blocker = openBlockers(view, key)[0]
  const blockerTitle = blocker ? view.issues[blocker]?.title : undefined
  const subs = progress(view, key)
  const description = descriptionHead(issue.description)
  return (
    <div className="rq-d-issue-in">
      <div className="rq-d-issue-facts">
        <span>
          <StatusIcon status={issue.status} />
          {STATUS_LABEL[issue.status]}
        </span>
        <span>
          <Icon name="user-round" size="sm" />
          {assignee?.short ?? 'No assignee'}
        </span>
        {project && (
          <span>
            <ProjectIcon id={issue.project_id} size="sm" />
            {project}
            {epic && (
              <>
                <Icon name="chevron-right" size="sm" className="rq-d-issue-sep" />
                {epic}
              </>
            )}
          </span>
        )}
      </div>
      {description && <p className="rq-d-issue-desc">{clip(description, DESCRIPTION_MAX)}</p>}
      {blocker ? (
        <div className="rq-d-issue-state blocked">
          <Icon name="ban" size="sm" />
          Blocked by
          <Link className="key" to={path.issue(blocker)}>
            {blocker}
          </Link>
          {blockerTitle && <span className="rq-d-issue-dim">{blockerTitle}</span>}
        </div>
      ) : (
        subs && (
          <div className="rq-d-issue-state">
            <span className="rq-d-issue-bar" aria-hidden="true">
              <i style={{ width: `${(100 * subs.done) / subs.total}%` }} />
            </span>
            {subs.done} of {subs.total} sub-issues done
          </div>
        )
      )}
      <div className="rq-d-issue-foot">
        {activity && (
          <span className="rq-d-issue-act">
            <Icon name="activity" size="sm" />
            <span>
              {activity.actor && (
                <>
                  <b>{actor?.short}</b>{' '}
                </>
              )}
              {activity.what}
            </span>
            <When at={activity.at} />
          </span>
        )}
        <Link className="rq-d-issue-open" to={path.issue(key)}>
          Open issue
          <Icon name="arrow-up-right" size="sm" />
          {keys && <kbd>O</kbd>}
        </Link>
      </div>
    </div>
  )
}

/**
 * The issue a request belongs to: one line (status, key, title) that opens in place to a little
 * more of it, read live, with a way into the issue itself.
 */
export function IssueLine({ r, keys = true }: { r: AgentRequest; keys?: boolean }) {
  const [open, setOpen] = useState(false)
  const navigate = useNavigate()
  const id = useId()
  const issue = useReplica((s) => s.view.issues[r.issue_key])
  const href = path.issue(r.issue_key)
  useEffect(() => showHistory(r.issue_key), [r.issue_key])
  useIssueKeys(
    keys,
    () => setOpen((o) => !o),
    () => void navigate(href),
  )
  if (!issue) return null
  return (
    <div className={'rq-d-issue' + (open ? ' open' : '')}>
      <div className="rq-d-issue-line">
        <StatusIcon status={issue.status} />
        <Link className="key rq-d-issue-key" to={href} title={`Open ${issue.key}`}>
          {issue.key}
        </Link>
        <button className="rq-d-issue-toggle" aria-expanded={open} aria-controls={id} onClick={() => setOpen(!open)}>
          <span className="rq-d-issue-title">{issue.title}</span>
          <Icon name="chevron-down" size="sm" className="rq-d-issue-chev" />
          {keys && <kbd className="rq-d-issue-kbd">I</kbd>}
        </button>
      </div>
      <div className="rq-d-issue-more" id={id} inert={!open}>
        <Facts r={r} keys={keys} />
      </div>
    </div>
  )
}
