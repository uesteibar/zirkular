import { afterEach, describe, expect, it } from 'vitest'
import type { Workspace } from '../api'
import { closeMenu, filterItems, useMenu } from '../ui/menu'
import { openSwitcher } from './WorkspaceSwitcher'
import { useWorkspaces } from './workspaces'

const workspace = (id: string, slug: string): Workspace => ({ id, slug, name: slug, role: 'owner', owners: [] })
const anchor = { getBoundingClientRect: () => ({}) } as Element

afterEach(() => {
  closeMenu()
  useMenu.setState({ lastClosed: null })
})

describe('the menu of the workspace on screen', () => {
  const ACTIONS = ['Workspace settings', 'Members', 'Invite a human', 'Connect an agent', 'New project', '—', 'Create a workspace']

  /** Its rows as they are drawn: a line before the ones that start a set. */
  const rows = (list: Workspace[]) => {
    useWorkspaces.setState({ list, open: 'w1' })
    openSwitcher(anchor)
    return filterItems(useMenu.getState().menu!, '').flatMap((x) => [...(x.divided ? ['—'] : []), x.label])
  }

  it('leaves the list to the column when there is one', () => {
    expect(rows([workspace('w1', 'home'), workspace('w2', 'lab')])).toEqual(ACTIONS)
  })

  it('starts with my only workspace when there is no column', () => {
    expect(rows([workspace('w1', 'home')])).toEqual(['home', '—', ...ACTIONS])
  })
})
