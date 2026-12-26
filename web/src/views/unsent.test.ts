import { beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError } from '../api'
import type { PendingFile } from '../replica/fileActions'
import { useReplica } from '../replica/store'
import type { IssueFile } from '../replica/types'
import { useSession } from '../session'
import { commentDraft, deleteDraftFiles, forgetUnsent, keepUnsent, newIssueDraft, sendComment, showsDrafts, type CommentDraft, type DraftSlot, type NewIssueDraft } from './unsent'

let workspace = 'w_one'
vi.mock('../replica/store', async (original) => ({ ...(await original<object>()), replicaWorkspace: () => workspace }))

/** The device's storage. `full`: it takes nothing more, as when the quota is used up. */
const disk = new Map<string, string>()
let full = false
vi.stubGlobal('localStorage', {
  getItem: (k: string) => disk.get(k) ?? null,
  setItem: (k: string, v: string) => {
    if (full) throw new DOMException('full', 'QuotaExceededError')
    disk.set(k, v)
  },
  removeItem: (k: string) => void disk.delete(k),
  key: (i: number) => [...disk.keys()][i] ?? null,
  get length() {
    return disk.size
  },
})

const signIn = (id: string) => useSession.setState({ member: { id } as never })
const file = (id: string, over: Partial<IssueFile> = {}): IssueFile => ({ id, issue_key: 'ACM-1', name: `${id}.pdf`, size: 1, type: 'application/pdf', sha256: id, by: 'u1', at: 1, ...over })
const pending = (id: string, inline = false): PendingFile => ({ ...file(id, { issue_key: '' }), scope: 'new-issue-1', inline })
const comment = (over: Partial<CommentDraft> = {}): CommentDraft => ({ body: 'Half a thought', files: [], reply: null, ...over })
const issue = (over: Partial<NewIssueDraft> = {}): NewIssueDraft => ({
  title: 'Water the plants',
  description: '',
  project: 'p1',
  epic: null,
  status: 'todo',
  assignee: null,
  complexity: null,
  labels: [],
  extraLabels: [],
  due: null,
  repeat: null,
  files: [],
  ...over,
})

beforeEach(() => {
  vi.restoreAllMocks()
  full = false
  forgetUnsent()
  disk.clear()
  workspace = 'w_one'
  signIn('u1')
  useReplica.setState((s) => ({ view: { ...s.view, files: {} } }))
})

describe('a kept draft', () => {
  it('is read back by a page opened later', () => {
    commentDraft('ACM-1').write(comment({ reply: { issueKey: 'ACM-1', id: 'c1', author: 'u2', text: 'Why?' } }))
    newIssueDraft().write(issue({ labels: ['home'], due: { day: '2026-12-30', time: null } }))
    expect(commentDraft('ACM-1').read()).toMatchObject({ body: 'Half a thought', reply: { id: 'c1' } })
    expect(newIssueDraft().read()).toMatchObject({ title: 'Water the plants', labels: ['home'], due: { day: '2026-12-30' } })
  })

  it('belongs to one member and one workspace, also where two workspaces have the same key', () => {
    commentDraft('ACM-1').write(comment())
    newIssueDraft().write(issue())
    workspace = 'w_two'
    expect(commentDraft('ACM-1').read()).toBeUndefined()
    expect(newIssueDraft().read()).toBeUndefined()
    commentDraft('ACM-1').write(comment({ body: 'The other one' }))
    workspace = 'w_one'
    expect(commentDraft('ACM-1').read()?.body).toBe('Half a thought')
    signIn('u2')
    expect(commentDraft('ACM-1').read()).toBeUndefined()
  })

  it.each([
    ['a comment box with nothing in it', () => commentDraft('ACM-1'), comment(), comment({ body: '' })],
    ['picked properties without a title, a description or a file', () => newIssueDraft(), issue(), issue({ title: '  ', status: 'in_progress', labels: ['home'] })],
    ['a picture taken out of the text again', () => newIssueDraft(), issue(), issue({ title: '', files: [pending('a_1', true)] })],
  ])('is not made of %s', (_, open, written, empty) => {
    const draft = open() as DraftSlot<object>
    draft.write(written)
    draft.write(empty)
    expect(draft.read()).toBeUndefined()
    expect(disk.size).toBe(0)
  })

  it.each([
    ['a description', issue({ title: '', description: 'Twice a week' })],
    ['a file', issue({ title: '', files: [pending('a_1')] })],
    ['a picture in the text', issue({ title: '', description: '![a](/api/files/a_1/a_1.pdf)', files: [pending('a_1', true)] })],
  ])('is a new issue with only %s', (_, content) => {
    newIssueDraft().write(content)
    expect(newIssueDraft().read()).toBeDefined()
  })

  it('once sent is not written back by a page that still shows it', () => {
    const mine = newIssueDraft()
    mine.write(issue())
    const other = newIssueDraft()
    expect(other.sent()).toBe(false)
    mine.finish()
    other.write(issue({ title: 'Water the plants twice' }))
    expect(other.sent()).toBe(true)
    expect(newIssueDraft().read()).toBeUndefined()
  })

  it('after it was sent, what is typed next in that box is a new one', () => {
    const draft = commentDraft('ACM-1')
    draft.write(comment())
    draft.finish()
    draft.write(comment({ body: 'And another' }))
    expect(commentDraft('ACM-1').read()?.body).toBe('And another')
  })

  it('made by another page stays when this one, with an older one, is emptied or done', () => {
    const old = commentDraft('ACM-1')
    old.write(comment())
    commentDraft('ACM-1').finish()
    commentDraft('ACM-1').write(comment({ body: 'Newer' }))
    old.write(comment({ body: '' }))
    old.finish()
    expect(commentDraft('ACM-1').read()?.body).toBe('Newer')
  })

  it('is gone after a sign-out, and a page still open cannot put it back', () => {
    const draft = commentDraft('ACM-1')
    draft.write(comment())
    forgetUnsent()
    draft.write(comment())
    expect(disk.size).toBe(0)
    expect(commentDraft('ACM-1').read()).toBeUndefined()
  })

  it('stays in memory when the device takes nothing more', () => {
    const draft = commentDraft('ACM-1')
    draft.write(comment({ body: 'Before' }))
    full = true
    draft.write(comment({ body: 'After the quota' }))
    expect(commentDraft('ACM-1').read()?.body).toBe('After the quota')
    draft.finish()
    expect(commentDraft('ACM-1').read()).toBeUndefined()
    draft.write(comment({ body: 'Next' }))
    expect(commentDraft('ACM-1').read()?.body).toBe('Next')
  })
})

describe('a comment that did not go', () => {
  const failed = comment({ body: 'First try', files: [{ file: file('a_1'), inline: false }] })

  it('comes back before what was typed since, once', () => {
    commentDraft('ACM-1').write(comment({ body: 'Typed since' }))
    keepUnsent(commentDraft('ACM-1'), failed)
    expect(commentDraft('ACM-1').read()?.body).toBe('First try\n\nTyped since')
    keepUnsent(commentDraft('ACM-1'), failed)
    expect(commentDraft('ACM-1').read()?.body).toBe('First try\n\nTyped since')
    expect(commentDraft('ACM-1').read()?.files).toHaveLength(1)
  })

  it('goes to the box on screen, and not to the storage behind its back', () => {
    const got: CommentDraft[] = []
    const gone = showsDrafts(commentDraft('ACM-1').key, (d) => got.push(d))
    keepUnsent(commentDraft('ACM-1'), failed)
    gone()
    expect(got).toEqual([failed])
    expect(disk.size).toBe(0)
  })
})

describe('the key a comment is sent with', () => {
  const lost = () => vi.spyOn(api, 'comment').mockRejectedValue(new ApiError(0, 'unreachable', 'gone'))
  const reply = { issueKey: 'ACM-1', id: 'c1', author: 'u2', text: 'Why?' }
  const attached = [{ file: file('a_1'), inline: false }]

  /** As the box sends: what the kept draft was sent as goes along, and the draft is done. Returns the key that went out. */
  async function send(content: CommentDraft) {
    const calls = vi.mocked(api.comment).mock.calls
    const before = calls.length
    const draft = commentDraft('ACM-1')
    const again = draft.read()?.send
    draft.finish()
    sendComment('ACM-1', { ...content, send: again })
    await vi.waitFor(() => expect(calls.length).toBe(before + 1))
    await new Promise((done) => setTimeout(done))
    return calls[before]![4]
  }
  const kept = () => commentDraft('ACM-1').read()!

  it('stays with the draft that comes back, through a reload, and goes out again with the same content', async () => {
    lost()
    const content = comment({ files: attached, reply })
    const first = await send(content)
    expect(first).toBeTruthy()
    expect(kept().body).toBe(content.body)
    // Another box of the same issue, as a page loaded later has, writes what it shows before it is sent.
    commentDraft('ACM-1').write(content)
    expect(await send(kept())).toBe(first)
    expect(await send(kept())).toBe(first)
  })

  it.each([
    ['text', { body: 'Another thought' }],
    ['files', { files: [] }],
    ['reply', { reply: null }],
  ])('is new once the %s changed', async (_, changed) => {
    lost()
    const content = comment({ files: attached, reply })
    const first = await send(content)
    commentDraft('ACM-1').write({ ...content, ...changed })
    const second = await send({ ...content, ...changed })
    expect(second).toBeTruthy()
    expect(second).not.toBe(first)
  })

  it('is kept by the box on screen, which takes the comment back', async () => {
    lost()
    const box = commentDraft('ACM-1')
    const off = showsDrafts(box.key, (failed) => box.write({ body: failed.body, files: failed.files, reply: failed.reply }))
    const first = await send(comment())
    off()
    expect(await send(kept())).toBe(first)
  })

  it('is forgotten with a box that was emptied', async () => {
    lost()
    const first = await send(comment())
    commentDraft('ACM-1').write(comment({ body: '' }))
    commentDraft('ACM-1').write(comment())
    expect(await send(kept())).not.toBe(first)
  })

  it('is forgotten once the comment went: the same words later are another comment', async () => {
    const sent = lost()
    const first = await send(comment())
    sent.mockResolvedValue({ events: [] })
    expect(await send(kept())).toBe(first)
    expect(commentDraft('ACM-1').read()).toBeUndefined()
    expect(await send(comment())).not.toBe(first)
  })

  it('is made for a draft that was stored without one', async () => {
    lost()
    disk.set(commentDraft('ACM-1').key, JSON.stringify({ ...comment(), id: 'stored' }))
    expect(kept().body).toBe('Half a thought')
    expect(await send(kept())).toBeTruthy()
  })
})

describe('signing out', () => {
  it('deletes the files only a draft holds, and none that a comment or an issue has by now', () => {
    const remove = vi.spyOn(api, 'removeFile').mockResolvedValue(undefined)
    useReplica.setState((s) => ({ view: { ...s.view, files: { a_1: file('a_1'), a_2: file('a_2', { comment_id: 'c9' }), a_4: file('a_4') } } }))
    commentDraft('ACM-1').write(comment({ files: [{ file: file('a_1'), inline: false }, { file: file('a_2'), inline: false }] }))
    workspace = 'w_two'
    newIssueDraft().write(issue({ files: [pending('a_3'), pending('a_4')] }))
    deleteDraftFiles()
    expect(remove.mock.calls.map((c) => c[0]).sort()).toEqual(['a_1', 'a_3'])
  })
})
