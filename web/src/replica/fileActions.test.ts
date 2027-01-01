import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../api'
import { useSession } from '../session'
import { resetToasts } from '../ui/toast'
import { lastToast } from '../ui/toast.testkit'
import { addComment } from './actions'
import { cancelUploads, discardHeld, discardPending, holdFile, keepPending, removeFile, removePending, uploadFile, uploadPending, useUploads } from './fileActions'
import { visibleFiles } from './files'
import { applyEvents } from './reducer'
import { receiveEvents, useReplica } from './store'
import { EMPTY_REPLICA, type IssueFile, type LogEvent } from './types'

const event = (seq: number, kind: string, payload: object): LogEvent => ({ seq, at: seq * 1000, actor: 'u1', kind, issue_key: 'ZIR-1', payload })
const created = event(1, 'issue.created', { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V' })
const meta = (id: string): IssueFile => ({ id, issue_key: 'ZIR-1', name: `${id}.png`, size: 4, type: 'image/png', sha256: 'x', by: 'u1', at: 2000 })
const added = (seq: number, id: string) => event(seq, 'file.added', meta(id))

const files = () => useReplica.getState().view.files
const png = (name = 'shot.png') => new File([new Uint8Array([1, 2, 3, 4])], name, { type: 'image/png' })

beforeEach(() => {
  const base = applyEvents(EMPTY_REPLICA, [created])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  useSession.setState({ member: { id: 'u1' } as Member })
  useUploads.setState({ items: [], held: {}, pending: {} })
  resetToasts()
})
afterEach(() => vi.restoreAllMocks())

describe('uploading a file', () => {
  it('shows its progress while it goes, then the file, and nothing left over', async () => {
    let finish!: () => void
    vi.spyOn(api, 'uploadFile').mockImplementation(
      (_key, _file, opts) =>
        new Promise((resolve) => {
          opts?.onProgress?.(0.5)
          finish = () => resolve({ events: [added(2, 'a_1')], file: meta('a_1') })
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
    expect(lastToast()?.message).toBe('That file is over the 50 MB limit')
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
    expect(lastToast()).toBeNull()
    expect(useUploads.getState().items).toEqual([])
  })
})

describe('files held for a comment that is not sent yet', () => {
  it('stay out of the issue\'s files until the comment goes', async () => {
    vi.spyOn(api, 'uploadFile').mockResolvedValue({ events: [added(2, 'a_1')], file: meta('a_1') })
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
    expect(send).toHaveBeenCalledWith('ZIR-1', 'see', ['a_1'], undefined, undefined)
  })

  it('are removed when the composer goes without sending them', async () => {
    receiveEvents([added(2, 'a_1')])
    holdFile('a_1')
    const remove = vi.spyOn(api, 'removeFile').mockResolvedValue()
    discardHeld(['a_1'])
    expect(remove).toHaveBeenCalledWith('a_1', { attached: true })
    expect(files()['a_1']).toBeUndefined()
    expect(lastToast()).toBeNull()
  })

  it('leaves one that a comment has by now to the comment', () => {
    receiveEvents([added(2, 'a_1'), event(3, 'comment.created', { id: 'c1', body: 'Sent elsewhere', attachments: ['a_1'] })])
    holdFile('a_1')
    const remove = vi.spyOn(api, 'removeFile').mockResolvedValue()
    discardHeld(['a_1'])
    expect(remove).not.toHaveBeenCalled()
    expect(files()['a_1']).toBeDefined()
  })
})

describe('removing a file', () => {
  beforeEach(() => receiveEvents([added(2, 'a_1')]))

  it('takes it off the screen and sends the DELETE at once', () => {
    const send = vi.spyOn(api, 'removeFile').mockResolvedValue()
    removeFile('a_1')
    expect(files()['a_1']).toBeUndefined()
    expect(send).toHaveBeenCalledWith('a_1', { attached: true })
  })

  it('Undo is a real restore, sent as soon as the removal is in, and the file is back at once', async () => {
    vi.spyOn(api, 'removeFile').mockResolvedValue()
    const restore = vi.spyOn(api, 'restoreFile').mockResolvedValue({ events: [event(4, 'file.restored', meta('a_1'))], file: meta('a_1') })
    const pending = removeFile('a_1')!
    receiveEvents([event(3, 'file.removed', meta('a_1'))])
    const undone = pending.undo()
    expect(files()['a_1']).toBeDefined()
    expect(await undone).toBe(true)
    expect(restore).toHaveBeenCalledWith('a_1')
    receiveEvents([event(4, 'file.restored', meta('a_1'))])
    expect(files()['a_1']).toBeDefined()
    expect(useReplica.getState().overlays).toHaveLength(0)
  })

  it('a file somebody already removed is gone all the same', async () => {
    vi.spyOn(api, 'removeFile').mockRejectedValue(new ApiError(404, 'not_found', 'No such file'))
    removeFile('a_1')
    receiveEvents([event(3, 'file.removed', meta('a_1'))])
    await Promise.resolve()
    expect(files()['a_1']).toBeUndefined()
  })
})

describe('files waiting for an issue that is not made yet', () => {
  const SCOPE = 'new-issue-1'
  const waiting = (id: string, name = `${id}.png`): IssueFile => ({ id, issue_key: '', name, size: 4, type: 'image/png', sha256: 'x', by: 'u1', at: 2000 })
  const send = (id: string) => vi.spyOn(api, 'uploadPendingFile').mockResolvedValueOnce({ events: [], file: waiting(id) })

  it('shows progress like any upload, then keeps the file for the dialog, and tells the log nothing', async () => {
    let finish!: () => void
    vi.spyOn(api, 'uploadPendingFile').mockImplementation(
      (_file, opts) =>
        new Promise((resolve) => {
          opts?.onProgress?.(0.25)
          finish = () => resolve({ events: [], file: waiting('a_1') })
        }),
    )
    const done = uploadPending(SCOPE, png(), true)
    expect(useUploads.getState().items).toMatchObject([{ issue_key: SCOPE, name: 'shot.png', fraction: 0.25 }])
    finish()
    expect(await done).toMatchObject({ id: 'a_1' })
    expect(useUploads.getState().items).toEqual([])
    expect(useUploads.getState().pending['a_1']).toMatchObject({ scope: SCOPE, inline: true })
    expect(files()).toEqual({})
  })

  it('one that was to show in the text but is no picture after all is listed as a file of the dialog, not dropped', async () => {
    const kept: IssueFile = { ...waiting('a_1', 'IMG_0001.heic'), type: 'application/octet-stream' }
    vi.spyOn(api, 'uploadPendingFile').mockResolvedValueOnce({ events: [], file: kept })
    await uploadPending(SCOPE, new File(['x'], 'IMG_0001.heic', { type: 'image/heic' }), true)
    expect(useUploads.getState().pending['a_1']).toMatchObject({ inline: false })
  })

  it('a refusal is told, and leaves nothing for the dialog', async () => {
    vi.spyOn(api, 'uploadPendingFile').mockRejectedValue(new ApiError(413, 'too_large', 'That file is over the 50 MB limit'))
    expect(await uploadPending(SCOPE, png(), true)).toBeNull()
    expect(lastToast()?.message).toBe('That file is over the 50 MB limit')
    expect(useUploads.getState().pending).toEqual({})
  })

  it('closing cancels what is on its way and deletes what is up, for this dialog only', async () => {
    send('a_1')
    send('a_2')
    await uploadPending(SCOPE, png(), true)
    await uploadPending('new-issue-2', png(), false)
    let signal: AbortSignal | undefined
    vi.spyOn(api, 'uploadPendingFile').mockImplementation(
      (_file, opts) =>
        new Promise((_resolve, reject) => {
          signal = opts?.signal
          signal?.addEventListener('abort', () => reject(new ApiError(0, 'aborted', 'Upload cancelled')))
        }),
    )
    const going = uploadPending(SCOPE, png(), true)
    const remove = vi.spyOn(api, 'removeFile').mockResolvedValue()
    discardPending(SCOPE)
    expect(signal?.aborted).toBe(true)
    expect(await going).toBeNull()
    expect(lastToast()).toBeNull()
    expect(remove.mock.calls).toEqual([['a_1']])
    expect(Object.keys(useUploads.getState().pending)).toEqual(['a_2'])
  })

  it('taking one out deletes it at once; a delete that fails is left to the sweep, unheard', async () => {
    send('a_1')
    await uploadPending(SCOPE, png(), false)
    const remove = vi.spyOn(api, 'removeFile').mockRejectedValue(new ApiError(404, 'not_found', 'No such file'))
    removePending('a_1')
    await Promise.resolve()
    expect(remove).toHaveBeenCalledWith('a_1')
    expect(useUploads.getState().pending).toEqual({})
    expect(lastToast()).toBeNull()
  })

  it('once the issue is made, the files it took are forgotten and the others deleted', async () => {
    send('a_1')
    send('a_2')
    await uploadPending(SCOPE, png(), true)
    await uploadPending(SCOPE, png(), false)
    const remove = vi.spyOn(api, 'removeFile').mockResolvedValue()
    keepPending(SCOPE, ['a_2'])
    expect(remove.mock.calls).toEqual([['a_1']])
    expect(useUploads.getState().pending).toEqual({})
  })
})
