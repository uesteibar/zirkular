import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Workspace } from '../api'
import { currentWorkspace, setCurrentWorkspace } from './workspace'
import { openWorkspace, putWorkspace, setWorkspaces, slugNow, useWorkspaces } from './workspaces'

const workspace = (id: string, slug: string): Workspace => ({ id, slug, name: slug, role: 'owner', owners: ['ada'] })
const home = workspace('w1', 'home')
const lab = workspace('w2', 'lab')

beforeEach(() => {
  useWorkspaces.setState({ list: [], open: null, former: {} })
  setWorkspaces([home, lab])
  openWorkspace(home)
})
afterEach(() => {
  setCurrentWorkspace('')
  vi.unstubAllGlobals()
})

describe('a workspace that gets another slug', () => {
  it('stays the one on screen, and calls name it by the new slug at once', () => {
    setWorkspaces([{ ...home, slug: 'casa' }, lab])
    expect(currentWorkspace()).toBe('casa')
  })

  it('is still found by the old one, for a link made before', () => {
    putWorkspace({ ...home, slug: 'casa' })
    expect(slugNow('home')).toBe('casa')
  })

  it('gives the old slug up to a workspace that takes it', () => {
    putWorkspace({ ...home, slug: 'casa' })
    putWorkspace({ ...lab, slug: 'home' })
    expect(slugNow('home')).toBe('home')
  })
})

it('a new workspace comes last: the list is oldest first', () => {
  putWorkspace(workspace('w3', 'club'))
  expect(useWorkspaces.getState().list.map((w) => w.slug)).toEqual(['home', 'lab', 'club'])
})
