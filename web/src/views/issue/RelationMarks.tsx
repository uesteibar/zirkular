import { openBlockers, parentOf, progress } from '../../replica/relations'
import { useReplica } from '../../replica/store'
import { PrMark, usePullRequestCount } from '../pullRequests/PrMark'
import { ProgressRing, RIcon } from './RelationIcons'

/** "2/5" for an issue with sub-issues, '' for any other: a string, so a card re-renders only when it changes. */
const useProgress = (key: string) =>
  useReplica((s) => {
    const p = progress(s.view, key)
    return p ? `${p.done}/${p.total}` : ''
  })

/** The open blockers of an issue, as one string for the same reason. */
const useBlockers = (key: string) => useReplica((s) => openBlockers(s.view, key).join(', '))

/** Whether an issue has a mark to show, so a card knows whether it has a chips line. Pass what `RelationMarks` gets. */
export const useHasMarks = (key: string, hidePullRequests = false) => {
  const prog = useProgress(key)
  const blockers = useBlockers(key)
  const pullRequests = usePullRequestCount(key)
  return !!prog || !!blockers || (!hidePullRequests && pullRequests > 0)
}

/** `› Parent title`, in gray after the key, for a sub-issue. Renders nothing for any other issue. */
export function ParentCrumb({ issueKey }: { issueKey: string }) {
  const parent = useReplica((s) => parentOf(s.view, issueKey))
  const title = useReplica((s) => (parent ? s.view.issues[parent]?.title : undefined))
  if (!parent || title === undefined) return null
  return (
    <span className="parent-crumb" data-tip={`Sub-issue of ${parent} ${title}`}>
      <span className="sep">›</span>
      <span className="pc-t">{title}</span>
    </span>
  )
}

/**
 * The small marks on a card or a row: sub-issue progress "2/5", a quiet blocked mark and, unless
 * hidden, the pull request count. Renders nothing for an issue without any. Drop it into the chips line.
 */
export function RelationMarks({ issueKey, hidePullRequests = false }: { issueKey: string; hidePullRequests?: boolean }) {
  const prog = useProgress(issueKey)
  const blockers = useBlockers(issueKey)
  const [done, total] = prog.split('/').map(Number)
  return (
    <>
      {prog && (
        <span className="rl-mark" data-tip={`${done} of ${total} sub-issues finished`}>
          <ProgressRing done={done!} total={total!} />
          {prog}
        </span>
      )}
      {blockers && (
        <span className="rl-mark" data-tip={`Blocked by ${blockers}`} aria-label={`Blocked by ${blockers}`}>
          <RIcon name="ban" />
        </span>
      )}
      {!hidePullRequests && <PrMark issueKey={issueKey} />}
    </>
  )
}
