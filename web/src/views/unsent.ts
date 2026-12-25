import { api, ApiError, isUnreachable, OFFLINE_CLAUSE } from '../api'
import { addComment } from '../replica/actions'
import { holdFile, type PendingFile } from '../replica/fileActions'
import { replicaWorkspace, useReplica } from '../replica/store'
import type { Complexity, IssueFile, Status } from '../replica/types'
import { useSession } from '../session'
import { goTo } from '../shell/navigator'
import { pathIn } from '../shell/routes'
import { currentWorkspace } from '../shell/workspace'
import { useWorkspaces } from '../shell/workspaces'
import type { Due } from '../ui/dueDate'
import type { RepeatDraft } from '../ui/RepeatPicker'
import { showToast, showWayBack } from '../ui/toast'
import type { ReplyTarget } from './replyTarget'

/** A file uploaded for a comment, and whether the text shows it (a picture pasted in) or a chip does. */
export type Held = { file: IssueFile; inline: boolean }

export type CommentDraft = { body: string; files: Held[]; reply: ReplyTarget | null }

export type NewIssueDraft = {
  title: string
  /** Markdown. */
  description: string
  project: string
  epic: string | null
  status: Status
  assignee: string | null
  complexity: Complexity | null
  labels: string[]
  /** Labels made in the dialog: the server has them only once the issue is made. */
  extraLabels: string[]
  due: Due | null
  repeat: RepeatDraft | null
  files: PendingFile[]
}

/**
 * The drafts: what is being written and was not sent, one for each comment box and one for the New issue dialog, of each
 * member in each workspace. They are kept in the device's storage until they are sent, emptied or the session ends.
 */
const DRAFT_PREFIX = 'zk-draft'
/** The ids of the drafts that went out: a page that still shows one does not write it back. Cleared with the drafts. */
const SENT_KEY = `${DRAFT_PREFIX}-sent`
const SENT_KEPT = 50
const NEW_ISSUE = 'new-issue'

/** What the device did not take (storage full or blocked): newer than what it holds. `null` is a removal. */
const unsaved = new Map<string, string | null>()

function item(key: string): string | null {
  if (unsaved.has(key)) return unsaved.get(key)!
  try {
    return localStorage.getItem(key)
  } catch {
    return null
  }
}

function setItem(key: string, value: string) {
  try {
    localStorage.setItem(key, value)
    unsaved.delete(key)
  } catch {
    unsaved.set(key, value)
  }
}

function removeItem(key: string) {
  try {
    localStorage.removeItem(key)
    unsaved.delete(key)
  } catch {
    unsaved.set(key, null)
  }
}

function draftKeys(): string[] {
  const keys = new Set(unsaved.keys())
  try {
    for (let i = 0; i < localStorage.length; i++) keys.add(localStorage.key(i)!)
  } catch {
    // Blocked: what there is, is in memory.
  }
  return [...keys].filter((k) => k.startsWith(DRAFT_PREFIX))
}

function load<T>(key: string): T | undefined {
  try {
    return (JSON.parse(item(key) ?? 'null') as T | null) ?? undefined
  } catch {
    return undefined
  }
}

const sentIds = () => load<string[]>(SENT_KEY) ?? []

/** Not `randomUUID`: a server reached by plain http on a LAN has none. */
const newId = () => `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`

/** Where one box or dialog keeps its draft. Ask for it when the box opens: it stays with that member and workspace. */
export type DraftSlot<T> = {
  key: string
  read: () => T | undefined
  /** Keep what is on screen. Nothing worth keeping removes it. */
  write: (content: T) => void
  /** Sent, created or discarded: gone, and no page writes it back. What is typed next is a new draft. */
  finish: () => void
  /** Whether what this box shows was sent, here or in another page. */
  sent: () => boolean
}

function slot<T>(what: string, worth: (content: T) => boolean): DraftSlot<T> {
  const key = `${DRAFT_PREFIX}:${useSession.getState().member?.id}:${replicaWorkspace()}:${what}`
  const stillMine = sentBy()
  const stored = () => load<T & { id: string }>(key)
  let id = stored()?.id ?? newId()
  const sent = () => sentIds().includes(id)
  return {
    key,
    read: stored,
    sent,
    write(content) {
      if (!stillMine() || sent()) return
      if (worth(content)) setItem(key, JSON.stringify({ ...content, id }))
      // Another page may have started a draft of its own since: that one stays.
      else if (stored()?.id === id) removeItem(key)
    },
    finish() {
      if (!stillMine()) return
      setItem(SENT_KEY, JSON.stringify([...sentIds().slice(1 - SENT_KEPT), id]))
      if (stored()?.id === id) removeItem(key)
      id = newId()
    },
  }
}

export const commentDraft = (issueKey: string) =>
  slot<CommentDraft>(issueKey, (d) => !!(d.body || d.reply || d.files.some((h) => !h.inline)))

/** Picked properties alone are not a draft: they would come back with no words to explain them. */
export const newIssueDraft = () =>
  slot<NewIssueDraft>(NEW_ISSUE, (d) => !!(d.title.trim() || d.description.trim() || d.files.some((f) => !f.inline)))

/** The files a comment draft holds are not the issue's to list, also before its box is on screen. */
export function holdDrafted(issueKey: string) {
  for (const h of commentDraft(issueKey).read()?.files ?? []) holdFile(h.file.id)
}

/** The files of a draft that the server no longer has for me. */
export async function goneAmong<T extends { id: string }>(files: T[]): Promise<T[]> {
  const gone = await Promise.all(files.map((f) => api.fileGone(f.id)))
  return files.filter((_, i) => gone[i])
}

/** A comment that did not go, before what was typed since. */
export function together(failed: CommentDraft, since: CommentDraft | undefined): CommentDraft {
  if (!since) return failed
  const there = since.body === failed.body || since.body.startsWith(`${failed.body}\n\n`)
  const have = new Set(since.files.map((h) => h.file.id))
  return {
    body: there ? since.body : [failed.body, since.body].filter(Boolean).join('\n\n'),
    files: [...failed.files.filter((h) => !have.has(h.file.id)), ...since.files],
    reply: since.reply ?? failed.reply,
  }
}

/** The boxes on screen, by their draft: each takes in what did not go. */
const boxes = new Map<string, (failed: CommentDraft) => void>()

export function showsDrafts(key: string, takeIn: (failed: CommentDraft) => void): () => void {
  boxes.set(key, takeIn)
  return () => {
    if (boxes.get(key) === takeIn) boxes.delete(key)
  }
}

export function keepUnsent(draft: DraftSlot<CommentDraft>, failed: CommentDraft) {
  const box = boxes.get(draft.key)
  if (box) box(failed)
  else draft.write(together(failed, draft.read()))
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
  for (const key of draftKeys()) removeItem(key)
}

/**
 * Before a sign-out, while the session can still delete them: the files only a draft holds. Best effort and not waited
 * for. A file that a comment (or, for a new issue, any issue) has by now is left alone.
 */
export function deleteDraftFiles() {
  const attached = useReplica.getState().view.files
  for (const key of draftKeys()) {
    for (const f of load<{ files?: (Held | PendingFile)[] }>(key)?.files ?? []) {
      const comment = 'file' in f
      const id = comment ? f.file.id : f.id
      if (comment ? attached[id]?.comment_id : attached[id]) continue
      api.removeFile(id, { quiet401: true }).catch(() => {})
    }
  }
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
  const draft = commentDraft(issueKey)
  const made = currentWorkspace()
  const reply = d.reply ? { id: d.reply.id, author: d.reply.author } : undefined
  void addComment(issueKey, d.body, d.files.map((h) => h.file.id), reply, (error) => {
    if (!stillMine()) return
    // Held again, so the issue's list does not show the files as its own.
    for (const h of d.files) holdFile(h.file.id)
    const shown = boxes.has(draft.key)
    keepUnsent(draft, d)
    if (shown) return showToast(notSent('your comment', error, 'Your text is still here'), 'x')
    const other = currentWorkspace() === made ? '' : ` in ${useWorkspaces.getState().list.find((w) => w.slug === made)?.name ?? made}`
    showWayBack(notSent(`your comment on ${issueKey}${other}`, error, 'Your text is kept'), () => goTo(pathIn(made).issue(issueKey)), 'Open')
  })
}
