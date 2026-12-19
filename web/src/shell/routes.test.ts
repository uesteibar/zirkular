import { describe, expect, it } from 'vitest'
import { groupId } from '../views/requestGroups'
import { oldInboxRedirect } from './routes'

describe('oldInboxRedirect', () => {
  it.each([
    ['a request', 'r_8f2k1'],
    ['the latest group of an issue', groupId('ZIR-4')],
    ['an older group of an issue', groupId('ZIR-4', 'r_1a')],
  ])('sends an old Inbox link to %s on to Decisions', (_, id) => {
    expect(oldInboxRedirect(id)).toBe('/decisions/' + id)
  })

  it.each(['ZIR-12', 'AB2-1', 'zir-12'])('keeps %s in the Inbox: it is an issue', (key) => {
    expect(oldInboxRedirect(key)).toBeNull()
  })
})
