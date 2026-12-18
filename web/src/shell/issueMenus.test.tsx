import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../replica/types'
import { closeMenu, useMenu } from '../ui/menu'
import { openIssueMenu } from './issueMenus'

const ev = (seq: number, kind: string, payload: object, issue_key: string | null = null): LogEvent => ({ seq, at: seq, actor: 'u1', kind, issue_key, payload })
const rect = (top: number, left: number, width: number, height: number) =>
  ({ top, left, width, height, right: left + width, bottom: top + height, x: left, y: top }) as DOMRect

describe('a property menu opened from a card', () => {
  beforeEach(() => {
    const base = applyEvents(EMPTY_REPLICA, [
      ev(1, 'project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }),
      ev(2, 'issue.created', { project_id: 'p1', number: 1, epic_id: null, title: 'First', description: '', status: 'todo', assignee_id: null, labels: ['ui'], rank: 'V' }, 'ZIR-1'),
    ])
    useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
  })
  afterEach(() => {
    closeMenu()
    useMenu.setState({ lastClosed: null })
  })

  it('hangs from the control that was clicked, not from the card', () => {
    const card = { getBoundingClientRect: () => rect(100, 40, 340, 120) }
    const chip = {
      closest: (sel: string) => (sel === '.kcard' ? card : null),
      getBoundingClientRect: () => rect(180, 150, 80, 24),
      setAttribute: () => {},
      removeAttribute: () => {},
    } as unknown as Element

    openIssueMenu('labels', 'ZIR-1', chip)

    expect(useMenu.getState().menu?.anchor).toEqual(rect(180, 150, 80, 24))
  })
})
