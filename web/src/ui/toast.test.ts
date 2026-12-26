import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { removeIssue } from '../views/removeIssue'
import { dismissButtons, dismissKey, dismissToast, holdToasts, pressToast, resetToasts, showToast, showUndo, useToast } from './toast'

vi.mock('../replica/actions', () => ({ deleteIssue: () => ({ undo: async () => true, sent: Promise.resolve(true) }) }))
vi.mock('../replica/store', () => ({ useReplica: { getState: () => ({ view: { issues: { 'ACME-1': { project_id: 'p' } } } }) } }))

beforeEach(() => vi.useFakeTimers())
afterEach(() => {
  resetToasts()
  vi.runAllTimers()
  vi.useRealTimers()
})

/** What shows, oldest (bottom of the stack) first. */
const onScreen = () => useToast.getState().toasts.filter((t) => !t.leaving && !t.vacated).map((t) => t.message)
const places = () => useToast.getState().toasts.map((t) => (t.vacated ? '' : t.message))
const offer = (message: string) => showToast(message, 'check', () => {})

describe('an Undo and the next message', () => {
  it('keeps the Undo of a delete when an issue is created right after', () => {
    removeIssue('ACME-1', vi.fn() as never)
    vi.advanceTimersByTime(1000)
    showToast('ACME-2 created')
    expect(onScreen()).toEqual(['ACME-1 deleted', 'ACME-2 created'])
  })

  it('lets each message leave on its own time', () => {
    offer('one deleted')
    vi.advanceTimersByTime(1000)
    showToast('two created')
    vi.advanceTimersByTime(2600)
    expect(onScreen()).toEqual(['one deleted'])
    vi.advanceTimersByTime(1400)
    expect(onScreen()).toEqual([])
  })

  it('keeps two Undos, each with its own change, even with equal words', () => {
    const first = vi.fn()
    const second = vi.fn()
    showToast('Epic archived', 'archive', first)
    showToast('Epic archived', 'archive', second)
    expect(useToast.getState().toasts.map((t) => t.undo)).toEqual([first, second])
  })
})

describe('at most three', () => {
  it('drops the oldest plain one first', () => {
    showToast('a')
    offer('b')
    showToast('c')
    showToast('d')
    expect(onScreen()).toEqual(['b', 'c', 'd'])
  })

  it('shows a plain one as a fourth over three buttons, for its short time', () => {
    offer('a')
    offer('b')
    offer('c')
    showToast('d')
    expect(onScreen()).toEqual(['a', 'b', 'c', 'd'])
    showToast('e')
    expect(onScreen()).toEqual(['a', 'b', 'c', 'e'])
    vi.advanceTimersByTime(2600)
    expect(onScreen()).toEqual(['a', 'b', 'c'])
  })

  it('gives the oldest button message up to a fourth one', () => {
    offer('a')
    offer('b')
    offer('c')
    showToast('d', 'x', () => {}, 'Retry')
    expect(onScreen()).toEqual(['b', 'c', 'd'])
  })
})

describe('the same words again', () => {
  it('renews a plain message instead of stacking it', () => {
    showToast('Link copied')
    vi.advanceTimersByTime(2000)
    showToast('Link copied')
    vi.advanceTimersByTime(2000)
    expect(onScreen()).toEqual(['Link copied'])
  })

  it('keeps one Retry for one field', () => {
    const latest = vi.fn()
    showToast('Could not save', 'x', () => {}, 'Retry', 'title')
    showToast('Could not save', 'x', latest, 'Retry', 'title')
    showToast('Could not save', 'x', () => {}, 'Retry', 'description')
    expect(useToast.getState().toasts).toHaveLength(2)
    expect(useToast.getState().toasts[0]!.undo).toBe(latest)
  })
})

describe('a held stack', () => {
  it('lets nothing leave on its time, then gives each its full time again', () => {
    offer('a')
    vi.advanceTimersByTime(4000)
    holdToasts('focus', true)
    showToast('b')
    vi.advanceTimersByTime(60_000)
    expect(onScreen()).toEqual(['a', 'b'])
    holdToasts('focus', false)
    vi.advanceTimersByTime(2599)
    expect(onScreen()).toEqual(['a', 'b'])
    vi.advanceTimersByTime(2401)
    expect(onScreen()).toEqual([])
  })

  it('keeps the place of one that goes under the pointer until the pointer leaves', () => {
    offer('a')
    offer('b')
    holdToasts('pointer', true)
    dismissToast(useToast.getState().toasts[0]!.id)
    vi.advanceTimersByTime(1000)
    expect(places()).toEqual(['', 'b'])
    holdToasts('pointer', false)
    expect(places()).toEqual(['b'])
  })

  it('keeps no place for the keyboard', () => {
    offer('a')
    holdToasts('focus', true)
    dismissToast(useToast.getState().toasts[0]!.id)
    vi.advanceTimersByTime(1000)
    expect(places()).toEqual([])
  })
})

describe('a change that did not happen', () => {
  it('takes its Undo with it and leaves the failure and the other Undo', async () => {
    offer('ACME-1 deleted')
    let refuse: (ok: boolean) => void = () => {}
    showUndo('ACME-2 deleted', 'trash-2', { sent: new Promise((resolve) => (refuse = resolve)), undo: () => {} })
    showToast('This issue is claimed', 'x')
    refuse(false)
    await vi.advanceTimersByTimeAsync(0)
    expect(onScreen()).toEqual(['ACME-1 deleted', 'This issue is claimed'])
  })
})

describe('leaving a workspace', () => {
  it('removes every button message and keeps the plain ones', () => {
    offer('a')
    showToast('b')
    offer('c')
    dismissButtons()
    expect(onScreen()).toEqual(['b'])
  })
})

describe('what runs when a message goes with its button not pressed', () => {
  const gone = vi.fn()
  const undo = vi.fn()
  const offerGone = (message: string, key?: string) => showToast(message, 'check', undo, undefined, key, gone)
  const last = () => useToast.getState().toasts.at(-1)!
  beforeEach(() => {
    gone.mockClear()
    undo.mockClear()
  })

  const leaves: [string, (withdraw: () => void) => void][] = [
    ['its time is over', () => vi.advanceTimersByTime(5000)],
    ['newer offers take its room', () => ['b', 'c', 'd'].forEach(offer)],
    ['one with the same key renews it', () => void showToast('newer', 'check', () => {}, undefined, 'draft')],
    ['it is dismissed', () => dismissToast(useToast.getState().toasts[0]!.id)],
    ['its key is dismissed', () => dismissKey('draft')],
    ['the workspace is left', () => dismissButtons()],
    ['it is withdrawn', (withdraw) => withdraw()],
  ]

  it.each(leaves)('runs once when %s', (_, leave) => {
    const withdraw = offerGone('a', 'draft')
    expect(gone).not.toHaveBeenCalled()
    leave(withdraw)
    expect(gone).toHaveBeenCalledTimes(1)
    withdraw()
    vi.runAllTimers()
    expect(gone).toHaveBeenCalledTimes(1)
  })

  it('runs once when the same plain words renew it', () => {
    showToast('Saved', 'check', undefined, undefined, undefined, gone)
    showToast('Saved')
    vi.runAllTimers()
    expect(gone).toHaveBeenCalledTimes(1)
  })

  it('never runs after the button was pressed', () => {
    const withdraw = offerGone('a')
    const toast = last()
    pressToast(toast)
    pressToast(toast)
    withdraw()
    vi.runAllTimers()
    expect(undo).toHaveBeenCalledTimes(1)
    expect(gone).not.toHaveBeenCalled()
  })

  it('does not run while the stack is held, and does after', () => {
    offerGone('a')
    holdToasts('pointer', true)
    vi.advanceTimersByTime(60_000)
    expect(gone).not.toHaveBeenCalled()
    holdToasts('pointer', false)
    vi.advanceTimersByTime(5000)
    expect(gone).toHaveBeenCalledTimes(1)
  })
})
