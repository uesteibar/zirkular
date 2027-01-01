import { claimSummary, isStale } from '../replica/claims'
import { releaseClaim } from '../replica/actions'
import type { Issue } from '../replica/types'
import { useSession } from '../session'
import { useMember } from '../ui/people'
import { useNow } from '../ui/time'

/** The quiet line under Assignee in the issue panel. Humans can release; a stale claim is shown muted. */
export function ClaimLine({ issue }: { issue: Issue }) {
  const now = useNow()
  const human = useSession((s) => s.member?.kind === 'human')
  const holder = useMember(issue.claim?.member)
  const claim = issue.claim
  if (!claim) return null
  const stale = isStale(claim, now)
  return (
    <div className={'claim-line' + (stale ? ' stale' : '')}>
      <span className="claim-text">
        Claimed by {claimSummary(claim, holder, now)}
        {stale && <em>stale</em>}
      </span>
      {claim.url && !stale && (
        <a className="claim-release claim-open" href={claim.url} rel="noreferrer">
          Open
        </a>
      )}
      {human && (
        <button className="claim-release" onClick={() => void releaseClaim(issue.key)}>
          Release
        </button>
      )}
    </div>
  )
}
