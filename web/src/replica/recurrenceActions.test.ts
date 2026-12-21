import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, type Member } from '../api'
import { useSession } from '../session'
import { useToast } from '../ui/toast'
import { createRecurrence, deleteRecurrence, setRecurrencePaused, updateRecurrence } from './recurrenceActions'
import { applyEvents, KIND } from './reducer'
import { receiveEvents, useReplica } from './store'
import { EMPTY_REPLICA, type LogEvent, type Recurrence, type RecurrenceRead } from './types'

const recurrence: Recurrence = {
  id: 'rec1',
  project_id: 'p1',
  text: 'every day',
  rule: 'FREQ=DAILY',
  rule_kind: 'rrule',
  sentence: 'Every day',
  tz: 'Europe/Madrid',
  starts_at: 1_000,
  template: { title: 'Water the plants', description: '', labels: [], assignee_id: null, epic_id: null, complexity: null },
  paused: false,
  maker_id: 'u1',
  created_at: 1_000,
  updated_at: 1_000,
}
const read = (r: Recurrence): RecurrenceRead => ({ ...r, open_copy: null, next_at: 5_000, queued: 0, ended: false })
const project: LogEvent = { seq: 1, at: 500, actor: 'u1', kind: 'project.created', issue_key: null, payload: { id: 'p1', key: 'ZIR', name: 'Zirkular' } }
const created: LogEvent = { seq: 2, at: 1_000, actor: 'u1', kind: KIND.recurrenceCreated, issue_key: null, payload: recurrence }
const logged = (seq: number, kind: string, payload: object): LogEvent => ({ seq, at: seq * 1_000, actor: 'u1', kind, issue_key: null, payload })

const shown = () => useReplica.getState().view.recurrences['rec1']
const overlays = () => useReplica.getState().overlays

describe('recurrence actions', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    const base = applyEvents(EMPTY_REPLICA, [project, created])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
    useSession.setState({ member: { id: 'u1' } as Member })
  })
  afterEach(() => {
    vi.useRealTimers()
    vi.restoreAllMocks()
  })

  it('a new rule shows its sentence at once, and stays while the log has not brought the change yet', async () => {
    const changed = { ...recurrence, text: 'every weekday at 9', rule: 'FREQ=WEEKLY', sentence: 'Every weekday at 09:00' }
    vi.spyOn(api, 'updateRecurrence').mockResolvedValue({ recurrence: read(changed), events: [] })
    const preview = { rule: changed.rule, rule_kind: 'rrule' as const, sentence: changed.sentence, tz: 'Europe/Madrid', next: [] }
    const sent = updateRecurrence('rec1', { text: changed.text }, preview)
    expect(shown()?.sentence).toBe('Every weekday at 09:00')
    await vi.advanceTimersByTimeAsync(0)
    expect(shown()?.sentence).toBe('Every weekday at 09:00')
    receiveEvents([logged(3, KIND.recurrenceUpdated, { id: 'rec1', text: { from: 'every day', to: changed.text }, rule: { from: 'FREQ=DAILY', to: changed.rule }, sentence: { from: 'Every day', to: changed.sentence } })])
    expect(await sent).toBe(true)
    expect(shown()?.sentence).toBe('Every weekday at 09:00')
    expect(overlays()).toHaveLength(0)
  })

  it('a template field is sent by its own name and shows at once', async () => {
    const send = vi.spyOn(api, 'updateRecurrence').mockResolvedValue({ recurrence: read(recurrence), events: [] })
    void updateRecurrence('rec1', { assignee_id: 'u2' })
    expect(shown()?.template.assignee_id).toBe('u2')
    await vi.advanceTimersByTimeAsync(0)
    expect(send).toHaveBeenCalledWith('rec1', { assignee_id: 'u2' }, undefined)
  })

  it('pausing shows at once; a refused write puts it back and says why', async () => {
    vi.spyOn(api, 'updateRecurrence').mockRejectedValue(new ApiError(403, 'forbidden', 'Not yours to change'))
    const sent = setRecurrencePaused('rec1', true)
    expect(shown()?.paused).toBe(true)
    expect(await sent).toBe(false)
    expect(shown()?.paused).toBe(false)
    expect(useToast.getState().toast?.message).toBe('Not yours to change')
  })

  it('a delete takes it away at once, and Undo brings it back once the delete is in', async () => {
    vi.spyOn(api, 'deleteRecurrence').mockResolvedValue()
    const restore = vi.spyOn(api, 'restoreRecurrence').mockResolvedValue({ recurrence: read(recurrence), events: [] })
    const undone = deleteRecurrence('rec1')!.undo()
    expect(shown()).toBeDefined()
    receiveEvents([logged(3, KIND.recurrenceDeleted, recurrence)])
    await vi.advanceTimersByTimeAsync(0)
    expect(restore).toHaveBeenCalledWith('rec1')
    expect(shown()).toBeDefined()
    receiveEvents([logged(4, KIND.recurrenceRestored, recurrence)])
    expect(await undone).toBe(true)
    expect(shown()).toBeDefined()
    expect(overlays()).toHaveLength(0)
  })

  it('a delete goes out at once and the recurrence leaves every list', () => {
    const send = vi.spyOn(api, 'deleteRecurrence').mockResolvedValue()
    deleteRecurrence('rec1')
    expect(send).toHaveBeenCalledWith('rec1')
    expect(shown()).toBeUndefined()
  })

  it('a create answers the recurrence once the replica holds it, so its page opens on it', async () => {
    const made = { ...recurrence, id: 'rec2' }
    vi.spyOn(api, 'createRecurrence').mockResolvedValue({ recurrence: read(made), events: [] })
    const answer = createRecurrence('p1', { text: 'every day', title: 'Water the plants' })
    await vi.advanceTimersByTimeAsync(0)
    receiveEvents([logged(3, KIND.recurrenceCreated, made)])
    expect((await answer)?.id).toBe('rec2')
    expect(useReplica.getState().view.recurrences['rec2']).toBeDefined()
  })

  it('a create the server refuses says why and answers nothing', async () => {
    vi.spyOn(api, 'createRecurrence').mockRejectedValue(new ApiError(400, 'invalid', 'The title is empty'))
    expect(await createRecurrence('p1', { text: 'every day', title: '' })).toBeNull()
    expect(useToast.getState().toast?.message).toBe('The title is empty')
  })
})
