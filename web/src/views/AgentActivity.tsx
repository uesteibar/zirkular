import { currentActivity, useActivities, type AgentActivity } from '../replica/agentActivity'
import type { Issue } from '../replica/types'
import { Icon } from '../ui/icons'
import { useMember } from '../ui/people'
import { rel, useNow } from '../ui/time'

/** What the agent of `issue` does now, if it is known to do anything. */
export function useActivity(issue: Issue): AgentActivity | undefined {
  const now = useNow()
  return useActivities((s) => currentActivity(s.all, issue, now))
}

function StateIcon({ state }: Pick<AgentActivity, 'state'>) {
  return state === 'working' ? <Icon name="loader" className="spin" /> : <Icon name="hourglass" />
}

/** On the corner of the assignee avatar: a turning arc while a turn runs, a clock while work waits for a slot. */
export function ActivityBadge({ state }: Pick<AgentActivity, 'state'>) {
  return (
    <span className={'av-badge ' + state} aria-hidden="true">
      {state === 'working' ? (
        <svg viewBox="0 0 11 11">
          <circle cx="5.5" cy="5.5" r="2.6" strokeDasharray="11 6" />
        </svg>
      ) : (
        <svg viewBox="0 0 8 8">
          <path d="M4 2v2.2l1.4 1" />
        </svg>
      )}
    </span>
  )
}

/** In the open issue, above the claim: who works on it or that it waits, for how long, and why. */
export function ActivityLine({ issue }: { issue: Issue }) {
  const now = useNow()
  const activity = useActivity(issue)
  const who = useMember(activity?.member)
  if (!activity) return null
  return (
    <div className="activity-line">
      <span className="al-main">
        <StateIcon state={activity.state} />
        <span>{activity.state === 'working' ? `${who?.short ?? 'Agent'} is working now` : 'Queued'}</span>
        <span className="al-time">{rel(activity.since, now)}</span>
      </span>
      {activity.reason && <span className="al-why">{activity.reason}</span>}
    </div>
  )
}
