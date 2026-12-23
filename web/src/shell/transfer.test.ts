import { describe, expect, it } from 'vitest'
import type { Workspace, WorkspaceRole } from '../api'
import { transferLosses, transferTargets } from './transfer'

const workspace = (id: string, role: WorkspaceRole): Workspace => ({ id, slug: id, name: id, role, owners: [] })

describe('where a project of the workspace on screen can go', () => {
  it('is every other workspace that I own', () => {
    const list = [workspace('home', 'owner'), workspace('acme', 'owner'), workspace('club', 'member')]
    expect(transferTargets(list, 'home').map((w) => w.id)).toEqual(['acme'])
  })

  it('is nowhere when I do not own the one it is in', () => {
    const list = [workspace('home', 'member'), workspace('acme', 'owner')]
    expect(transferTargets(list, 'home')).toEqual([])
  })
})

describe('what a transfer says it clears', () => {
  it.each([
    [{ assigned: 0, requests: 0 }, []],
    [
      { assigned: 1, requests: 1 },
      ['1 issue is assigned to someone who is not in Acme; it will be unassigned.', '1 open request from or to someone who is not there will be withdrawn.'],
    ],
    [
      { assigned: 2, requests: 3 },
      ['2 issues are assigned to people who are not in Acme; they will be unassigned.', '3 open requests from or to people who are not there will be withdrawn.'],
    ],
  ])('%o', (left, lines) => {
    expect(transferLosses(left, 'Acme')).toEqual(lines)
  })
})
