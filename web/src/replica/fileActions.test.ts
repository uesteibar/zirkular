import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../api'
import { useSession } from '../session'
import { useToast } from '../ui/toast'
import { addComment } from './actions'
import { cancelUploads, discardHeld, holdFile, removeFile, uploadFile, useUploads } from './fileActions'
import { visibleFiles } from './files'
import { applyEvents } from './reducer'
import { receiveEvents, useReplica } from './store'
import { EMPTY_REPLICA, type IssueFile, type LogEvent } from './types'

const event = (seq: number, kind: string, payload: object): LogEvent => ({ seq, at: seq * 1000, actor: 'u1', kind, issue_key: 'ZIR-1', payload })
const created = event(1, 'issue.created', { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' })
const meta = (id: string): IssueFile => ({ id, issue_key: 'ZIR-1', name: `${id}.png`, size: 4, type: 'image/png', sha256: 'x', by: 'u1', at: 2000 })
const added = (seq: number, id: string) => event(seq, 'attachment.added', meta(id))

const files = () => useReplica.getState().view.files
const png = (name = 'shot.png') => new File([new Uint8Array([1, 2, 3, 4])], name, { type: 'image/png' })

beforeEach(() => {
  const base = applyEvents(EMPTY_REPLICA, [created])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'u1' } as Member })
  useUploads.setState({ items: [], held: {} })
  useToast.setState({ toast: null })
})
afterEach(() => vi.restoreAllMocks())

describe('uploading a file', () => {
  it('shows its progress while it goes, then the file, and nothing left over', async () => {
    let finish!: () => void
    vi.spyOn(api, 'uploadFile').mockImplementation(
      (_key, _file, opts) =>
        new Promise((resolve) => {
          opts?.onProgress?.(0.5)
          finish = () => resolve({ events: [added(2, 'a_1')], attachment: meta('a_1') })
        }),
    )
    const done = uploadFile('ZIR-1', png())
    expect(useUploads.getState().items).toMatchObject([{ issue_key: 'ZIR-1', name: 'shot.png', fraction: 0.5 }])
    finish()
    expect(await done).toMatchObject({ id: 'a_1' })
    expect(useUploads.getState().items).toEqual([])
    expect(files()['a_1']).toBeDefined()
  })

  it('a refusal is told with the server\'s reason and leaves no row and no file', async () => {
    vi.spyOn(api, 'uploadFile').mockRejectedValue(new ApiError(413, 'too_large', 'That file is over the 50 MB limit'))
    expect(await uploadFile('ZIR-1', png())).toBeNull()
    expect(useToast.getState().toast?.message).toBe('That file is over the 50 MB limit')
    expect(useUploads.getState().items).toEqual([])
    expect(files()).toEqual({})
  })

  it('leaving the page cancels what is on its way, without a word', async () => {
    let signal: AbortSignal | undefined
    vi.spyOn(api, 'uploadFile').mockImplementation(
      (_key, _file, opts) =>
        new Promise((_resolve, reject) => {
          signal = opts?.signal
          signal?.addEventListener('abort', () => reject(new ApiError(0, 'aborted', 'Upload cancelled')))
        }),
    )
    const done = uploadFile('ZIR-1', png())
    cancelUploads('ZIR-1')
    expect(signal?.aborted).toBe(true)
    expect(await done).toBeNull()
    expect(useToast.getState().toast).toBeNull()
    expect(useUploads.getState().items).toEqual([])
  })
})

describe('files held for a comment that is not sent yet', () => {
  it('stay out of the issue\'s files until the comment goes', async () => {
    vi.spyOn(api, 'uploadFile').mockResolvedValue({ events: [added(2, 'a_1')], attachment: meta('a_1') })
    await uploadFile('ZIR-1', png(), { hold: true })
    const state = () => visibleFiles(files(), 'ZIR-1', useUploads.getState().held).map((f) => f.id)
    expect(state()).toEqual([])
    vi.spyOn(api, 'comment').mockResolvedValue({ events: [] })
    void addComment('ZIR-1', 'see', ['a_1'])
    expect(files()['a_1']?.comment_id).toMatch(/^local-/)
    expect(state()).toEqual(['a_1'])
  })

  it('sends their ids with the comment', async () => {
    const send = vi.spyOn(api, 'comment').mockResolvedValue({ events: [] })
    await addComment('ZIR-1', 'see', ['a_1'])
    expect(send).toHaveBeenCalledWith('ZIR-1', 'see', ['a_1'])
  })

  it('are removed when the composer goes without sending them', async () => {
    receiveEvents([added(2, 'a_1')])
    holdFile('a_1')
    const remove = vi.spyOn(api, 'removeFile').mockResolvedValue()
    discardHeld(['a_1'])
    expect(remove).toHaveBeenCalledWith('a_1')
    expect(files()['a_1']).toBeUndefined()
    expect(useToast.getState().toast).toBeNull()
  })
})

describe('removing a file', () => {
  beforeEach(() => receiveEvents([added(2, 'a_1')]))

  it('takes it off the screen and sends the DELETE at once', () => {
    const send = vi.spyOn(api, 'removeFile').mockResolvedValue()
    removeFile('a_1')
    expect(files()['a_1']).toBeUndefined()
    expect(send).toHaveBeenCalledWith('a_1')
  })

  it('Undo is a real restore, sent as soon as the removal is in, and the file is back at once', async () => {
    vi.spyOn(api, 'removeFile').mockResolvedValue()
    const restore = vi.spyOn(api, 'restoreFile').mockResolvedValue({ events: [event(4, 'attachment.restored', meta('a_1'))], attachment: meta('a_1') })
    const pending = removeFile('a_1')!
    receiveEvents([event(3, 'attachment.removed', meta('a_1'))])
    const undone = pending.undo()
    expect(files()['a_1']).toBeDefined()
    expect(await undone).toBe(true)
    expect(restore).toHaveBeenCalledWith('a_1')
    receiveEvents([event(4, 'attachment.restored', meta('a_1'))])
    expect(files()['a_1']).toBeDefined()
    expect(useReplica.getState().overlays).toHaveLength(0)
  })

  it('a file somebody already removed is gone all the same', async () => {
    vi.spyOn(api, 'removeFile').mockRejectedValue(new ApiError(404, 'not_found', 'No such file'))
    removeFile('a_1')
    receiveEvents([event(3, 'attachment.removed', meta('a_1'))])
    await Promise.resolve()
    expect(files()['a_1']).toBeUndefined()
  })
})
