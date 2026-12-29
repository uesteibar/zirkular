import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { cleanSlug, slugProblem, suggestSlug } from './workspaceSlug'

describe('the slug suggested for a name', () => {
  it.each([
    ['Acme', 'acme'],
    ['My Home & Garden', 'my-home-garden'],
    ['  Café Ümlaut  ', 'cafe-umlaut'],
    ['Studio 54!', 'studio-54'],
    ['A name that goes on for much longer than it may', 'a-name-that-goes-on-for-much-lon'],
    ['A name that goes on for much lo nger', 'a-name-that-goes-on-for-much-lo'],
    ['', ''],
    ['東京', ''],
  ])('%s → %s', (name, slug) => {
    expect(suggestSlug(name)).toBe(slug)
  })
})

describe('a slug as it is typed', () => {
  it('keeps a hyphen at the end, so the next word can follow it', () => {
    expect(cleanSlug('My Home ')).toBe('my-home-')
  })
})

/** The addresses the app keeps for itself, the same list the server and Android are held to. */
const RESERVED = JSON.parse(readFileSync(new URL('../../../android/parity/reserved-slugs.json', import.meta.url), 'utf8')) as string[]

describe('what is wrong with a slug', () => {
  it.each(['acme', 'my-home', 'b2', 'inbox', 'x'.repeat(32)])('nothing: %s', (slug) => {
    expect(slugProblem(slug)).toBeNull()
  })

  it.each(['a', '-acme', 'acme-', 'Acme', 'my home', 'x'.repeat(33)])('its shape: %s', (slug) => {
    expect(slugProblem(slug)).toMatch(/2 to 32/)
  })


  it.each(RESERVED)('an address of the app itself: %s', (slug) => {
    expect(slugProblem(slug)).toBe(`“${slug}” is an address Zirkular uses itself`)
  })
})
