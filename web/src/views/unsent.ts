import { newId } from '../newId'
import { api, ApiError, isUnreachable, OFFLINE_CLAUSE } from '../api'
import { addComment } from '../replica/actions'
import { holdFile, type PendingFile } from '../replica/fileActions'
import { replicaWorkspace, useReplica } from '../replica/store'
import type { Complexity, IssueFile, Replica, Status } from '../replica/types'
import { useSession } from '../session'
import type { DueChoice } from '../shell/newIssueDue'
import type { RepeatChoice } from '../shell/newIssueRepeat'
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

/** The key a write went out with, and what it then said: a repeat of the same is answered with the first (law 40). */
export type SentAs = { key: string; of: string }

export type CommentDraft = { body: string; files: Held[]; reply: ReplyTarget | null; send?: SentAs }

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
  /** What a create would send. It may come from words of the text, which are read again when the draft opens. */
  due: Due | null
  /** What was done about it. A draft of an older version has none. */
  dueChoice?: DueChoice
  /** What a create would send. It may come from words of the text, as `due` does. */
  repeat: RepeatDraft | null
  /** What was done about it. A draft of an older version has none. */
  repeatChoice?: RepeatChoice
  files: PendingFile[]
  /** What its create went out as. */
  send?: SentAs
}

/** A create that went out from a draft, and what of its title there was already: what shows up later is what it made. */
export type Creating = { kind: 'issue' | 'recurrence'; project: string; title: string; had: string[] }

/**
 * The drafts: what is being written and was not sent, one for each comment box, one for the New issue dialog and one for
 * each epic's description that was too long, of each member in each workspace. They are kept in the device's storage until
 * they are sent, emptied or the session ends.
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

/** Where one box or dialog keeps its draft. Ask for it when the box opens: it stays with that member and workspace. */
export type DraftSlot<T> = {
  key: string
  read: () => (T & { creating?: Creating }) | undefined
  /** Keep what is on screen. Nothing worth keeping removes it. */
  write: (content: T) => void
  /** Note on the stored draft that it is being created; nothing takes the note off. It holds while the words stay. */
  creating: (what: Creating | undefined) => void
  /** Note on the stored draft what a send of it went out as. It goes with the draft. */
  sentAs: (send: SentAs | undefined) => void
  /** Sent, created or discarded: gone, and no page writes it back. What is typed next is a new draft. */
  finish: () => void
  /** Whether what this box shows was sent, here or in another page. */
  sent: () => boolean
}

/** `words`: what of the content, once changed, makes it another thing than what was sent. */
function slot<T>(what: string, worth: (content: T) => boolean, words: (content: T) => string = () => ''): DraftSlot<T> {
  const key = `${DRAFT_PREFIX}:${useSession.getState().member?.id}:${replicaWorkspace()}:${what}`
  const stillMine = sentBy()
  const stored = () => load<T & { id: string; creating?: Creating }>(key)
  let id = stored()?.id ?? newId()
  const sent = () => sentIds().includes(id)
  return {
    key,
    read: stored,
    sent,
    write(content) {
      if (!stillMine() || sent()) return
      const was = stored()
      if (worth(content)) {
        const creating = was?.id === id && words(was) === words(content) ? was.creating : undefined
        const send = (content as { send?: SentAs }).send ?? (was as { send?: SentAs } | undefined)?.send
        setItem(key, JSON.stringify({ ...content, id, creating, send }))
      }
      // Another page may have started a draft of its own since: that one stays.
      else if (was?.id === id) removeItem(key)
    },
    creating(what) {
      const was = stored()
      if (stillMine() && !sent() && was?.id === id) setItem(key, JSON.stringify({ ...was, creating: what }))
    },
    sentAs(send) {
      const was = stored()
      if (stillMine() && !sent() && was && send) setItem(key, JSON.stringify({ ...was, send }))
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

/** An issue changed its key: what is being written on it goes along. */
export function carryCommentDraft(from: string, to: string) {
  const old = commentDraft(from)
  const written = old.read()
  if (!written) return
  commentDraft(to).write(written)
  old.finish()
}

/** An epic's description that is too long to save. */
export const epicDescriptionDraft = (epicId: string) => slot<{ body: string }>(`epic-${epicId}`, (d) => !!d.body)

/** Picked properties alone are not a draft: they would come back with no words to explain them. */
export const newIssueDraft = () =>
  slot<NewIssueDraft>(NEW_ISSUE, worthKeeping, (d) => JSON.stringify([d.title, d.description, d.project, d.files.map((f) => f.id).sort()]))

export const worthKeeping = (d: NewIssueDraft) => !!(d.title.trim() || d.description.trim() || d.files.some((f) => !f.inline))

/** The issues, or recurrences, of this title in this project: their keys or ids, and who made each. */
function titled(r: Replica, { kind, project, title }: Omit<Creating, 'had'>): { id: string; by: string }[] {
  if (kind === 'issue') return Object.values(r.issues).flatMap((i) => (i.project_id === project && i.title === title ? [{ id: i.key, by: i.creator_id }] : []))
  return Object.values(r.recurrences).flatMap((c) => (c.project_id === project && c.template.title === title ? [{ id: c.id, by: c.maker_id }] : []))
}

export const creatingNow = (r: Replica, what: Omit<Creating, 'had'>): Creating => ({ ...what, had: titled(r, what).map((t) => t.id) })

/** What a create made, if it got there: one of mine of that title that was not there when it went out. */
export function madeBy(r: Replica, me: string | undefined, sent: Creating): string | undefined {
  return titled(r, sent).find((t) => t.by === me && !sent.had.includes(t.id))?.id
}

/** What was turned down in either draft stays so. */
function refusedBy<K extends 'dueChoice' | 'repeatChoice'>(old: NewIssueDraft, since: NewIssueDraft, key: K): Partial<NewIssueDraft> {
  const [was, now] = [old[key], since[key]]
  return was && now ? { [key]: { ...was, refused: [...was.refused, ...now.refused] } } : {}
}

/**
 * A discarded draft brought back over what was written since: none of it is lost. The discarded one leads, and the newer
 * title, if both have one, and description go under its description.
 */
function broughtBack(old: NewIssueDraft, since: NewIssueDraft | undefined): NewIssueDraft {
  if (!since || !worthKeeping(since)) return old
  const title = old.title.trim() ? old.title : since.title
  const more = [since.title.trim() === title.trim() ? '' : since.title.trim(), since.description === old.description ? '' : since.description]
  const have = new Set(old.files.map((f) => f.id))
  return {
    ...old,
    title,
    description: [old.description, ...more].filter((s) => s.trim()).join('\n\n'),
    extraLabels: [...new Set([...old.extraLabels, ...since.extraLabels])],
    ...refusedBy(old, since, 'dueChoice'),
    ...refusedBy(old, since, 'repeatChoice'),
    files: [...old.files, ...since.files.filter((f) => !have.has(f.id))],
  }
}

/** The New issue dialog on screen: it takes in a discarded draft that is brought back. */
let dialog: ((old: NewIssueDraft, together: typeof broughtBack) => void) | null = null

export function showsNewIssue(takeIn: NonNullable<typeof dialog>): () => void {
  dialog = takeIn
  return () => {
    if (dialog === takeIn) dialog = null
  }
}

/** The discard that can still be undone: the files it keeps on the server, and what takes its toast away. */
let offered: { files: PendingFile[]; withdraw?: () => void } | null = null

/** There is one draft to bring back: a newer discard takes the place of the older offer, which ends. */
const DISCARDED = 'discarded-draft'

/** "Draft discarded", with Undo. Its files are deleted once the toast is gone without it. */
export function offerUndiscard(old: NewIssueDraft) {
  const stillMine = sentBy()
  const offer: NonNullable<typeof offered> = { files: old.files }
  const undo = () => {
    if (!stillMine()) return
    offered = null
    if (dialog) return dialog(old, broughtBack)
    const slot = newIssueDraft()
    slot.write(broughtBack(old, slot.read()))
  }
  const gone = () => {
    if (!stillMine()) return
    offered = null
    const attached = useReplica.getState().view.files
    for (const f of offer.files) if (!attached[f.id]) api.removeFile(f.id).catch(() => {})
  }
  const withdraw = showToast('Draft discarded', 'trash-2', undo, undefined, DISCARDED, gone)
  // Set after: showing it ends the offer before.
  offered = offer
  offer.withdraw = withdraw
}

/** A create makes the offer moot: an Undo while it is on its way would bring the draft into what is about to be sent. */
export function endUndiscard() {
  offered?.withdraw?.()
}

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
    send: since.send ?? failed.send,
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
  if (box) {
    box(failed)
    draft.sentAs(failed.send)
  } else draft.write(together(failed, draft.read()))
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
  // After the count moved: neither its Undo nor its end does anything now.
  endUndiscard()
  offered = null
}

/**
 * Before a sign-out, while the session can still delete them: the files only a draft holds. Best effort and not waited
 * for. A file that a comment (or, for a new issue, any issue) has by now is left alone.
 */
export function deleteDraftFiles() {
  const attached = useReplica.getState().view.files
  const drafted = draftKeys().map((key) => load<{ files?: (Held | PendingFile)[] }>(key)?.files ?? [])
  for (const files of [...drafted, offered?.files ?? []]) {
    for (const f of files) {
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

const contentOf = (d: CommentDraft) => JSON.stringify([d.body.trim(), d.files.map((h) => h.file.id).sort(), d.reply?.id ?? null])

/** The same content as the send that did not go keeps its key; anything else is another write. */
export const sendAs = (was: SentAs | undefined, of: string): SentAs => (was?.of === of ? was : { key: newId(), of })

/** Send a comment. The box is already empty: on failure the draft is kept, and the box takes it back. */
export function sendComment(issueKey: string, d: CommentDraft) {
  const stillMine = sentBy()
  const draft = commentDraft(issueKey)
  const made = currentWorkspace()
  const reply = d.reply ? { id: d.reply.id, author: d.reply.author } : undefined
  const send = sendAs(d.send, contentOf(d))
  void addComment(issueKey, d.body, d.files.map((h) => h.file.id), reply, send.key, (error) => {
    if (!stillMine()) return
    // Held again, so the issue's list does not show the files as its own.
    for (const h of d.files) holdFile(h.file.id)
    const shown = boxes.has(draft.key)
    keepUnsent(draft, { ...d, send })
    if (shown) return showToast(notSent('your comment', error, 'Your text is still here'), 'x')
    const other = currentWorkspace() === made ? '' : ` in ${useWorkspaces.getState().list.find((w) => w.slug === made)?.name ?? made}`
    showWayBack(notSent(`your comment on ${issueKey}${other}`, error, 'Your text is kept'), () => goTo(pathIn(made).issue(issueKey)), 'Open', `unsent-comment:${draft.key}`)
  })
}
