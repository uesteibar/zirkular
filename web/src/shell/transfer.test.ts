import { describe, expect, it } from 'vitest'
import type { Workspace, WorkspaceRole } from '../api'
import { transferTargets } from './transfer'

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
