import { describe, expect, it } from 'vitest'
import { chosenVersion } from './newsVersion'

describe('which news indicator the review shows', () => {
  it.each([
    ['the default', '', '', 'count'],
    ['the one the address asks for', '?ws-indicator=line', '', 'line'],
    ['the one asked for before', '?x=1', 'line', 'line'],
    ['the address over the one from before', '?ws-indicator=count', 'line', 'count'],
    ['the one from before, when the address asks for no real one', '?ws-indicator=both', 'line', 'line'],
  ])('%s', (_, search, before, version) => {
    expect(chosenVersion(search, before)).toBe(version)
  })
})
