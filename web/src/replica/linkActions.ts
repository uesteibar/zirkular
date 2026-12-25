import { create } from 'zustand'
import { api, type IssuePatch, type LinkRelation } from '../api'
import { useSession } from '../session'
import { startAction } from '../shell/action'
import { showToast } from '../ui/toast'
import { createIssue, statusGate, undoStatus, patchLeft } from './actions'
import { answerToUndo } from './waiting'
import { lockOwner } from './ownership'
import { KIND } from './reducer'
import { closePlan, isFinished, linkProblem, LINK } from './relations'
import { commit, localEvent, useReplica } from './store'
import type { IssueLink, LinkKind, LogEvent, Status } from './types'

/** A sub-issue is planned work, not parked work: it starts in Todo. */
export const NEW_SUB_STATUS: Status = 'todo'

const view = () => useReplica.getState().view
const me = () => useSession.getState().member!.id

/** What `to` is to `from`, in the server's words: the relation of a link written from `from`'s side. */
const RELATION: Record<LinkKind, LinkRelation> = {
  [LINK.blocks]: 'blocks',
  [LINK.relates]: 'relates',
  [LINK.duplicateOf]: 'duplicate_of',
  [LINK.parent]: 'parent',
}

const linkEvent = (kind: string, l: IssueLink) => localEvent(me(), kind, l.from, { kind: l.kind, from: l.from, to: l.to })
const statusEvent = (key: string, from: Status, to: Status) => localEvent(me(), KIND.issueUpdated, key, { status: { from, to } })
const ref = (l: IssueLink) => ({ relation: RELATION[l.kind], key: l.to })

/** Link two issues. Says why when it cannot be done and sends nothing. */
export async function linkIssues(kind: LinkKind, from: string, to: string): Promise<boolean> {
  const problem = linkProblem(view(), kind, from, to)
  if (problem) {
    showToast(problem.line, 'x')
    return false
  }
  const link: IssueLink = { kind, from, to }
  return commit([linkEvent(KIND.issueLinked, link)], () => api.updateIssue(from, { add_links: [ref(link)] }))
}

/** What was removed, read from the issue that was updated. */
function unlinkedLine(l: IssueLink): string {
  switch (l.kind) {
    case LINK.parent:
      return `${l.from} removed from ${l.to}`
    case LINK.blocks:
      return `${l.from} no longer blocks ${l.to}`
    case LINK.duplicateOf:
      return `${l.from} is no longer a duplicate of ${l.to}`
    default:
      return `${l.from} no longer related to ${l.to}`
  }
}

/** Takes the link away at once. The toast has an Undo that puts it back, as delete and close do. */
export async function unlinkIssues(link: IssueLink): Promise<boolean> {
  const ok = await commit([linkEvent(KIND.issueUnlinked, link)], () => api.updateIssue(link.from, { remove_links: [ref(link)] }))
  if (ok) {
    showToast(unlinkedLine(link), 'link', () => void commit([linkEvent(KIND.issueLinked, link)], () => api.updateIssue(link.from, { add_links: [ref(link)] })))
  }
  return ok
}

/** A new issue in the parent's project and epic, linked under it. Resolves to its key, or null after a toast. */
export async function addSubIssue(parentKey: string, title: string): Promise<string | null> {
  const parent = view().issues[parentKey]
  if (!parent) return null
  const act = startAction()
  const key = await createIssue({ project_id: parent.project_id, title, epic_id: parent.epic_id, status: NEW_SUB_STATUS }, act)
  if (!key) return key
  // After a switch the link cannot be checked or shown against the replica on screen: the server checks it.
  if (act.left()) await patchLeft(act, key, { add_links: [{ relation: LINK.parent, key: parentKey }] })
  else await linkIssues(LINK.parent, key, parentKey)
  return key
}

/**
 * "Duplicate of": the link, and the duplicate goes to Canceled with an Undo, as the server does it. An
 * agent's issue only gets the link (a human cannot move it), and the toast says so.
 */
export async function markDuplicate(dup: string, canonical: string): Promise<void> {
  const problem = linkProblem(view(), LINK.duplicateOf, dup, canonical)
  const issue = view().issues[dup]
  if (problem || !issue) return void (problem && showToast(problem.line, 'x'))
  const link: IssueLink = { kind: LINK.duplicateOf, from: dup, to: canonical }
  const owner = lockOwner(view(), issue, me())
  const cancels = !owner && !isFinished(issue.status)
  const local: LogEvent[] = [linkEvent(KIND.issueLinked, link)]
  if (cancels) local.push(statusEvent(dup, issue.status, 'canceled'))
  if (!(await commit(local, () => api.updateIssue(dup, { add_links: [ref(link)] })))) return
  const undo = (patch: IssuePatch, events: LogEvent[]) => () => void commit(events, () => answerToUndo(dup, patch.status, api.updateIssue(dup, patch)))
  if (owner) {
    const stays = `${dup} is assigned to ${owner.short}, so it stays open. Linked as a duplicate of ${canonical}.`
    return showToast(stays, 'link', undo({ remove_links: [ref(link)] }, [linkEvent(KIND.issueUnlinked, link)]))
  }
  if (!cancels) {
    return showToast(`${dup} linked as a duplicate of ${canonical}`, 'link', undo({ remove_links: [ref(link)] }, [linkEvent(KIND.issueUnlinked, link)]))
  }
  showToast(
    `${dup} is a duplicate of ${canonical} and was canceled`,
    'check',
    undo({ status: issue.status, remove_links: [ref(link)] }, [linkEvent(KIND.issueUnlinked, link), statusEvent(dup, 'canceled', issue.status)]),
  )
}

// --- closing a parent --------------------------------------------------------------------

export type CloseAsk = { key: string; status: Status; close: string[]; stay: { key: string; agent: string }[] }

type CloseStore = { ask: CloseAsk | null }
export const useCloseAsk = create<CloseStore>(() => ({ ask: null }))
export const dismissCloseAsk = () => useCloseAsk.setState({ ask: null })

/** The seam: closing a parent with open sub-issues asks first. */
function gate(key: string, status: Status): boolean {
  if (!isFinished(status)) return false
  const plan = closePlan(view(), key, me())
  if (!plan.close.length && !plan.stay.length) return false
  useCloseAsk.setState({
    ask: {
      key,
      status,
      close: plan.close.map((i) => i.key),
      stay: plan.stay.map((i) => ({ key: i.key, agent: view().members[i.assignee_id!]?.short ?? 'an agent' })),
    },
  })
  return true
}

/** Takes over status changes while the app is mounted. Returns what puts it back. */
export function installCloseGate() {
  statusGate.current = gate
  return () => {
    if (statusGate.current === gate) statusGate.current = null
  }
}

/** The parent and its closable sub-issues close in one request; Undo puts each back where it was. */
export async function confirmClose(ask: CloseAsk): Promise<void> {
  dismissCloseAsk()
  const r = view()
  const keys = [ask.key, ...ask.close]
  const before = new Map(keys.map((k) => [k, r.issues[k]?.status] as const))
  const local = keys.filter((k) => before.get(k)).map((k) => statusEvent(k, before.get(k)!, ask.status))
  const ok = await commit(local, () => api.updateIssue(ask.key, { status: ask.status, close_sub_issues: true }))
  if (!ok) return
  const parts = [
    ask.close.length ? `${count(ask.close.length)} closed too` : '',
    ask.stay.length ? stayClause(ask.stay) : '',
  ].filter(Boolean)
  const outcome = ask.status === 'canceled' ? 'canceled' : 'marked Done'
  showToast([`${ask.key} ${outcome}`, ...parts].join('. ') + '.', 'check', () => {
    for (const [k, status] of before) if (status) void undoStatus(k, status)
  })
}

/** "2 assigned to Tenex and Scout stay open": agents keep what they own. */
export function stayClause(stay: CloseAsk['stay']) {
  const agents = [...new Set(stay.map((s) => s.agent))].join(' and ')
  return `${stay.length} assigned to ${agents} stay${stay.length === 1 ? 's' : ''} open`
}

export const count = (n: number) => `${n} sub-issue${n === 1 ? '' : 's'}`
