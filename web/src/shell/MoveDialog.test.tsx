import { renderToStaticMarkup } from 'react-dom/server'
import { beforeEach, describe, expect, it } from 'vitest'
import type { MoveOutcome } from '../api'
import { applyEvents } from '../replica/reducer'
import { useReplica } from '../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../replica/types'
import { MoveFacts } from './MoveDialog'

let seq = 0
const ev = (kind: string, payload: object, issue_key: string | null = null): LogEvent => ({ seq: ++seq, at: seq, actor: 'u1', kind, issue_key, payload })
const member = (id: string, kind: 'human' | 'agent', name: string) => ev('member.joined', { id, kind, name, short: name, avatar: 'orbit', email: null, role: null })

/** The lines of the list, one per fact and one per sub-issue, as they read. */
const read = (preview: MoveOutcome, target = 'p2') =>
  renderToStaticMarkup(<MoveFacts view={useReplica.getState().view} preview={preview} source="p1" target={target} />)
    .split('</li>')
    .map((li) => li.replace(/<[^>]*>/g, '').replace(/&#x27;/g, "'").trim())
    .filter(Boolean)

const issues = (...keys: [string, string, string][]): MoveOutcome['issues'] => keys.map(([from, to, title]) => ({ from, to, title }))
const nothing: MoveOutcome['removed'] = { epics: [], links: [], assignees: [], requests: [] }
const two = issues(['ZIR-31', 'WEB-14', 'Invite flow'], ['ZIR-32', 'WEB-15', 'Code entry screen'])

beforeEach(() => {
  seq = 0
  const base = applyEvents(EMPTY_REPLICA, [
    member('u1', 'human', 'Ana'),
    member('a1', 'agent', 'Scout'),
    ev('project.created', { id: 'p1', key: 'ZIR', name: 'Zirkular' }),
    ev('project.created', { id: 'p2', key: 'WEB', name: 'Website' }),
    ev('project.created', { id: 'p3', key: 'ANA', name: 'Personal', owner_id: 'u1' }),
  ])
  useReplica.setState({ base, view: base, overlays: [], phase: 'ready' })
})

describe('what a move asks about', () => {
  it('names the sub-issues that go and the new keys, and says the old ones stop working', () => {
    const lines = read({ issues: issues(['ZIR-31', 'WEB-14', 'Invite flow'], ['ZIR-32', 'WEB-15', 'Code entry screen'], ['ZIR-33', 'WEB-16', 'Email']), removed: nothing })
    expect(lines).toEqual([
      '2 sub-issues move with it',
      'ZIR-32 · Code entry screen',
      'ZIR-33 · Email',
      'New keys WEB-14 to WEB-16. Old keys stop working.',
    ])
  })

  it('says what each issue leaves behind', () => {
    const lines = read({
      issues: two,
      removed: {
        epics: [
          { key: 'ZIR-31', id: 'e1', name: 'Launch' },
          { key: 'ZIR-32', id: 'e1', name: 'Launch' },
        ],
        links: [
          { kind: 'blocks', from: 'ZIR-28', to: 'ZIR-31' },
          { kind: 'relates', from: 'ZIR-32', to: 'ZIR-9' },
        ],
        assignees: [
          { key: 'ZIR-31', member: 'a1' },
          { key: 'ZIR-32', member: 'a1' },
        ],
        requests: [{ key: 'ZIR-32', id: 'r1', to: 'a1', title: 'Which copy?' }],
      },
    })
    expect(lines.slice(2)).toEqual([
      'New keys WEB-14 and WEB-15. Old keys stop working.',
      'Leaves the epic Launch',
      'Removes blocked by ZIR-28, which stays in Zirkular',
      'Removes related to ZIR-9 from ZIR-32, which stays in Zirkular',
      'Scout cannot use Website and is removed from ZIR-31 and ZIR-32',
      'The request “Which copy?” to Scout on ZIR-32 is withdrawn',
    ])
  })

  it('says that only the owner will see them in a personal project with no agents', () => {
    expect(read({ issues: two, removed: nothing }, 'p3')).toContain('Only you will see them.')
    expect(read({ issues: two, removed: nothing }, 'p2')).not.toContain('Only you will see them.')
  })
})
