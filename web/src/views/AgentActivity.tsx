import { currentActivity, useActivities, type AgentActivity } from '../replica/agentActivity'
import type { Issue } from '../replica/types'
import { Icon } from '../ui/icons'
import { useMember } from '../ui/people'
import { rel, useNow } from '../ui/time'

const STATE_LABEL = { working: 'Working', queued: 'Queued' }

/** What the agent of `issue` does now, if it is known to do anything. */
export function useActivity(issue: Issue): AgentActivity | undefined {
  const now = useNow()
  return useActivities((s) => currentActivity(s.all, issue, now))
}

function StateIcon({ state }: Pick<AgentActivity, 'state'>) {
  return state === 'working' ? <Icon name="loader" className="spin" /> : <Icon name="hourglass" />
}

/** On a card or a row: a turn runs now, or work waits for a free slot. */
export function ActivityMark({ issue }: { issue: Issue }) {
  const activity = useActivity(issue)
  if (!activity) return null
  return (
    <span className={'activity-mark ' + activity.state}>
      <StateIcon state={activity.state} />
      <span>{STATE_LABEL[activity.state]}</span>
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
        <span>{activity.state === 'working' ? `${who?.short ?? 'Agent'} is working now` : STATE_LABEL.queued}</span>
        <span className="al-time">{rel(activity.since, now)}</span>
      </span>
      {activity.reason && <span className="al-why">{activity.reason}</span>}
    </div>
  )
}
