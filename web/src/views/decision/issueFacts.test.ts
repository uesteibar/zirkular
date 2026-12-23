import { describe, expect, it } from 'vitest'
import { KIND } from '../../replica/reducer'
import type { LogEvent } from '../../replica/types'
import { descriptionHead, latestActivity } from './issueFacts'

const ev = (seq: number, kind: string, payload: object, actor = 'tenex'): LogEvent => ({ seq, at: seq * 1000, actor, kind, issue_key: 'ZIR-1', payload })

describe('latestActivity', () => {
  it('names the last thing that happened on the issue, in a few words', () => {
    const history = [
      ev(1, KIND.issueCreated, {}),
      ev(2, KIND.issueUpdated, { status: { from: 'todo', to: 'in_progress' } }, 'unai'),
    ]
    expect(latestActivity(history, 'r1')).toEqual({ actor: 'unai', at: 2000, what: 'moved it to In progress' })
  })

  it('leaves out the request being read: it is not news on its own page', () => {
    const history = [ev(1, KIND.commentCreated, { id: 'c1', body: 'hi' }), ev(2, KIND.requestCreated, { id: 'r1' })]
    expect(latestActivity(history, 'r1')).toEqual({ actor: 'tenex', at: 1000, what: 'commented' })
  })

  it('gives the creation of a recurring copy to nobody', () => {
    const history = [ev(1, KIND.issueCreated, { recurrence_id: 'rc1' }, 'unai')]
    expect(latestActivity(history, 'r1')).toEqual({ actor: null, at: 1000, what: 'Created by a recurrence' })
  })

  it('names a due date change', () => {
    const set = [ev(1, KIND.issueUpdated, { due_date: { from: null, to: '2026-12-24' } }, 'unai')]
    const moved = [ev(1, KIND.issueUpdated, { due_date: { from: '2026-12-24', to: '2026-12-31' } }, 'unai')]
    const removed = [ev(1, KIND.issueUpdated, { due_date: { from: '2026-12-24', to: null } }, 'unai')]
    expect(latestActivity(set, 'r1')?.what).toBe('set the due date')
    expect(latestActivity(moved, 'r1')?.what).toBe('changed the due date')
    expect(latestActivity(removed, 'r1')?.what).toBe('removed the due date')
  })

  it('is empty for an issue whose history has not loaded', () => {
    expect(latestActivity([], 'r1')).toBeNull()
  })
})

describe('descriptionHead', () => {
  it('is the first paragraph of the description as plain text', () => {
    const md = '## Goal\n\nShip the **new** inbox, see [the brief](https://x.y/b) and `zir-34`.\nOn phones too.\n\n- one\n- two'
    expect(descriptionHead(md)).toBe('Ship the new inbox, see the brief and zir-34. On phones too.')
  })

  it('is empty for an issue without a description', () => {
    expect(descriptionHead('  \n')).toBe('')
  })
})
