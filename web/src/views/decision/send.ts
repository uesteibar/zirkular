import { answerRequest, answerToast, type AnswerHooks, type Undoable } from '../../replica/actions'
import { useReplica } from '../../replica/store'
import type { AgentRequest, AnswerDraft } from '../../replica/types'
import { goTo } from '../../shell/navigator'
import { path } from '../../shell/routes'
import { currentWorkspace } from '../../shell/workspace'
import { layerOpen } from '../../ui/layers'
import { showToast, showUndo, showWayBack } from '../../ui/toast'
import { keyGuard } from '../keyGuard'
import { notSent, sentBy, watchTyping } from '../unsent'
import { uploadingTo } from './pictures'
import { answerSending, answerUnsent, forgetSettledDrafts, recalledDraft, rememberDraft, summarize } from './draft'

const TOAST_SUMMARY_MAX = 48

useReplica.subscribe(forgetSettledDrafts)

const clip = (s: string, n: number) => (s.length > n ? s.slice(0, n - 1) + '…' : s)

/**
 * Sends an answer now; the toast says what went and offers Undo. `quiet`: the form shows
 * the answer with its own Undo, so no toast. Nothing goes while a picture for the answer is on its way up.
 */
export function sendAnswer(r: AgentRequest, body: AnswerDraft, agent: string, opts?: { quiet?: boolean; undone?: () => void }): Undoable | null {
  if (uploadingTo(r.id)) return null
  const after = whenSettled(r)
  const kept = recalledDraft(r)
  answerSending(r.id)
  const answer = answerRequest(r.id, body, after)
  if (!answer) return null
  // The toast stays while it is hovered: the log can have the answer by then, and the draft is gone. Reopened
  // elsewhere meanwhile, the request may hold something newer.
  const undoSend = () => {
    if (useReplica.getState().view.requests[r.id]?.state === 'answered') rememberDraft(r.id, kept)
    return answer.undo()
  }
  const sent = { ...answer, undo: undoSend }
  if (opts?.quiet) return sent
  const undo = () => {
    void sent.undo()
    opts?.undone?.()
  }
  showUndo(`Sent to ${agent}: ${clip(summarize(r, body), TOAST_SUMMARY_MAX)}`, 'check', { sent: sent.sent, undo }, answerToast(r.id))
  return sent
}

/**
 * What happens when the server has the answer, and when it does not get it. Then it stays in its request, and the
 * reader goes back to it, unless they are typing, have something open or have gone to another workspace meanwhile:
 * the toast offers the way.
 */
function whenSettled(r: AgentRequest): AnswerHooks {
  const stillMine = sentBy()
  const made = currentWorkspace()
  const at = location.pathname
  const back = at.startsWith(path.decisions()) ? path.decisions(r.id) : at
  const typing = watchTyping()
  const failed = (error: unknown) => {
    const typed = typing()
    if (!stillMine()) return
    const here = currentWorkspace() === made
    const now = here ? useReplica.getState().view.requests[r.id] : undefined
    // Answered or withdrawn by someone else: there is nothing to go back to.
    if (now && now.state !== 'pending') return showToast(notSent('your answer', error), 'x')
    // Going back closes whatever is open over the page, and takes the focus with it.
    const stay = typed || !here || layerOpen()
    answerUnsent(r.id, stay ? 'stay' : 'back')
    const message = notSent('your answer', error, 'It is still here')
    if (location.pathname === back) return showToast(message, 'x')
    const go = () => {
      keyGuard.focusMoved(Date.now())
      goTo(back)
    }
    if (stay) return showWayBack(message, go, 'Back to it', `unsent-answer:${made}/${r.id}`)
    showToast(message, 'x')
    go()
  }
  return { taken: typing, failed }
}
