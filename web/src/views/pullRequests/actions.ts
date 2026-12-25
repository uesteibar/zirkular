import { undoUpdate, updateIssue } from '../../replica/actions'
import { useReplica } from '../../replica/store'
import { showToast } from '../../ui/toast'
import { changePullRequests, describePullRequest, MAX_PULL_REQUESTS, normalizePullRequest } from './links'

export const NOT_A_PULL_REQUEST = 'That is not a pull request link'
export const ALREADY_LINKED = 'Already linked'
export const TOO_MANY = `An issue links at most ${MAX_PULL_REQUESTS} pull requests`

/** Link the pull request behind `raw`. Gives a line for the paste row when it will not go in, or null when it went. */
export function linkPullRequest(issueKey: string, raw: string): string | null {
  const url = normalizePullRequest(raw)
  if (!url) return NOT_A_PULL_REQUEST
  const linked = useReplica.getState().view.issues[issueKey]?.pull_requests ?? []
  if (linked.includes(url)) return ALREADY_LINKED
  if (changePullRequests(linked, [url], [])!.length > MAX_PULL_REQUESTS) return TOO_MANY
  void updateIssue(issueKey, { pull_requests: { add: [url] } })
  return null
}

/** Unlinks at once; the toast's Undo links it again. */
export async function unlinkPullRequest(issueKey: string, url: string): Promise<boolean> {
  const ok = await updateIssue(issueKey, { pull_requests: { remove: [url] } })
  if (ok) showToast(`Unlinked ${describePullRequest(url).label} from ${issueKey}`, 'link', () => void undoUpdate(issueKey, { pull_requests: { add: [url] } }))
  return ok
}
