import { activeClaim, claimSummary, claimTip, isStale } from '../replica/claims'
import { releaseClaim } from '../replica/actions'
import type { Issue } from '../replica/types'
import { useSession } from '../session'
import { useMember } from '../ui/people'
import { useNow } from '../ui/time'

/** A dotted ring around the assignee avatar while someone handles the issue now. A stale claim shows nothing. */
export function ClaimDot({ issue }: { issue: Issue }) {
  const now = useNow()
  const claim = activeClaim(issue, now)
  const holder = useMember(claim?.member)
  if (!claim) return null
  return <span className="claim-ring" data-tip={claimTip(claim, holder, now)} />
}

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
        Handled by {claimSummary(claim, holder, now)}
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
