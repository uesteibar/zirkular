import { create } from 'zustand'
import { ApiError, isUnreachable, OFFLINE_CLAUSE } from '../api'
import { addComment } from '../replica/actions'
import { holdFile } from '../replica/fileActions'
import { replicaWorkspace } from '../replica/store'
import type { IssueFile } from '../replica/types'
import { goTo } from '../shell/navigator'
import { pathIn } from '../shell/routes'
import { currentWorkspace } from '../shell/workspace'
import { useWorkspaces } from '../shell/workspaces'
import { showToast, showWayBack } from '../ui/toast'
import type { ReplyTarget } from './replyTarget'

/** A file uploaded for a comment, and whether the text shows it (a picture pasted in) or a chip does. */
export type Held = { file: IssueFile; inline: boolean }

export type CommentDraft = { body: string; files: Held[]; reply: ReplyTarget | null }

/** Comments that did not reach the server, by workspace and issue. In memory only: a reload or a sign-out drops them. */
export const useUnsent = create<Record<string, CommentDraft>>(() => ({}))

/** Two workspaces can both have KEY-1. */
export const unsentKey = (issueKey: string) => `${replicaWorkspace()}/${issueKey}`

export function keepUnsent(key: string, d: CommentDraft) {
  const had = useUnsent.getState()[key]
  useUnsent.setState({
    [key]: had ? { body: [had.body, d.body].filter(Boolean).join('\n\n'), files: [...had.files, ...d.files], reply: had.reply ?? d.reply } : d,
  })
}

export function takeUnsent(key: string): CommentDraft | undefined {
  const { [key]: taken, ...rest } = useUnsent.getState()
  if (taken) useUnsent.setState(rest, true)
  return taken
}

/** The boxes on screen, by the draft each one takes. */
const boxes = new Set<string>()

export function boxShown(key: string): () => void {
  boxes.add(key)
  return () => void boxes.delete(key)
}

/** Counts the sign-ins this page has seen: what failed for one is never shown to the next. */
let session = 0

/** For a write on its way: whether the same person is still signed in. */
export function sentBy() {
  const mine = session
  return () => mine === session
}

export function forgetUnsent() {
  session++
  useUnsent.setState({}, true)
}

/** Watches for typing until asked: the returned function says whether there was any, and stops watching. */
export function watchTyping(): () => boolean {
  let typed = false
  const mark = () => (typed = true)
  document.addEventListener('input', mark, true)
  return () => {
    document.removeEventListener('input', mark, true)
    return typed
  }
}

/** What a toast says of a write that did not go. A refusal gives its reason, a lost line says so, a broken server neither. */
export function notSent(what: string, error: unknown, kept?: string): string {
  const refused = error instanceof ApiError && error.status >= 400 && error.status < 500
  const why = refused ? `: ${error.message.replace(/\.$/, '')}` : isUnreachable(error) ? `. ${OFFLINE_CLAUSE}` : ''
  const said = `Could not send ${what}${why}`
  return kept ? `${said}. ${kept}` : said
}

/** Send a comment. The box is already empty: on failure the draft is kept, and the box takes it back. */
export function sendComment(issueKey: string, d: CommentDraft) {
  const stillMine = sentBy()
  const key = unsentKey(issueKey)
  const made = currentWorkspace()
  const reply = d.reply ? { id: d.reply.id, author: d.reply.author } : undefined
  void addComment(issueKey, d.body, d.files.map((h) => h.file.id), reply, (error) => {
    if (!stillMine()) return
    // Held again, so the issue's list does not show the files as its own.
    for (const h of d.files) holdFile(h.file.id)
    keepUnsent(key, d)
    if (boxes.has(key)) return showToast(notSent('your comment', error, 'Your text is still here'), 'x')
    const other = currentWorkspace() === made ? '' : ` in ${useWorkspaces.getState().list.find((w) => w.slug === made)?.name ?? made}`
    showWayBack(notSent(`your comment on ${issueKey}${other}`, error, 'Your text is kept'), () => goTo(pathIn(made).issue(issueKey)), 'Open')
  })
}
