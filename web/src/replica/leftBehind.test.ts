import { describe, expect, it } from 'vitest'
import { leftBehind } from './leftBehind'
import type { AgentRequest, Issue, Replica } from './types'

const issue = (key: string, project_id: string, assignee_id: string | null, status = 'todo') =>
  ({ key, project_id, assignee_id, status }) as Issue

const request = (id: string, issue_key: string, to: string, state = 'pending', from = 'ana') => ({ id, issue_key, from, to, state }) as AgentRequest

const view = (issues: Issue[], requests: AgentRequest[] = []) =>
  ({
    issues: Object.fromEntries(issues.map((i) => [i.key, i])),
    requests: Object.fromEntries(requests.map((r) => [r.id, r])),
  }) as unknown as Replica

describe('what a project loses when it goes to another workspace', () => {
  it('counts its issues whose assignee is not there, done ones too', () => {
    const v = view([
      issue('WEB-1', 'web', 'bo'),
      issue('WEB-2', 'web', 'rex', 'done'),
      issue('WEB-3', 'web', 'ana'),
      issue('WEB-4', 'web', null),
      issue('MOB-1', 'mob', 'bo'),
    ])
    expect(leftBehind(v, 'web', ['ana'])).toEqual({ assigned: 2, requests: 0 })
  })

  it('counts its open requests to people who are not there', () => {
    const v = view(
      [issue('WEB-1', 'web', null), issue('MOB-1', 'mob', null)],
      [
        request('r1', 'WEB-1', 'bo'),
        request('r2', 'WEB-1', 'bo', 'answered'),
        request('r3', 'WEB-1', 'ana'),
        request('r4', 'MOB-1', 'bo'),
      ],
    )
    expect(leftBehind(v, 'web', ['ana'])).toEqual({ assigned: 0, requests: 1 })
  })

  it('counts an open request once when who asked or who is asked is not there', () => {
    const v = view(
      [issue('WEB-1', 'web', null)],
      [request('r1', 'WEB-1', 'ana', 'pending', 'rex'), request('r2', 'WEB-1', 'bo', 'pending', 'rex'), request('r3', 'WEB-1', 'ana', 'answered', 'rex')],
    )
    expect(leftBehind(v, 'web', ['ana'])).toEqual({ assigned: 0, requests: 2 })
  })

  it('is nothing when everyone is there', () => {
    expect(leftBehind(view([issue('WEB-1', 'web', 'bo')], [request('r1', 'WEB-1', 'bo', 'pending', 'bo')]), 'web', ['bo'])).toEqual({ assigned: 0, requests: 0 })
  })
})
