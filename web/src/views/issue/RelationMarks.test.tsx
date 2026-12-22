import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { applyEvents } from '../../replica/reducer'
import { useReplica } from '../../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../../replica/types'
import { RelationMarks, useHasMarks } from './RelationMarks'

const created: LogEvent = {
  seq: 1,
  at: 1_000,
  actor: 'u1',
  kind: 'issue.created',
  issue_key: 'ZIR-1',
  payload: { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' },
}

/** A static render reads the store's initial state, so the issue goes there. */
function withPullRequest() {
  const view = applyEvents(EMPTY_REPLICA, [created])
  const issue = view.issues['ZIR-1']!
  const linked = { ...issue, pull_requests: ['https://github.com/uesteibar/zirkular/pull/1'] }
  useReplica.setState({ view: { ...view, issues: { 'ZIR-1': linked } } })
  Object.assign(useReplica.getInitialState(), useReplica.getState())
}

function HasMarks({ hidePullRequests }: { hidePullRequests?: boolean }) {
  return <>{String(useHasMarks('ZIR-1', hidePullRequests))}</>
}

describe('pull requests among the relation marks', () => {
  it('show on a row, and count as a mark', () => {
    withPullRequest()
    expect(renderToStaticMarkup(<RelationMarks issueKey="ZIR-1" />)).toContain('pr-mark')
    expect(renderToStaticMarkup(<HasMarks />)).toBe('true')
  })

  it('are left out where hidden, and give no chips line of their own', () => {
    withPullRequest()
    expect(renderToStaticMarkup(<RelationMarks issueKey="ZIR-1" hidePullRequests />)).toBe('')
    expect(renderToStaticMarkup(<HasMarks hidePullRequests />)).toBe('false')
  })
})
