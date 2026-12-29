import { readFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'
import type { Release } from '../api'
import { newsOf, type Item } from './news'

type Fixture = {
  releases: Record<string, Omit<Release, 'version'>>
  cases: { name: string; releases: string[]; seen: string | null; card: { version: string; title: string; text: string } | null; list: string[]; earlier: string[] }[]
}
const fixture = JSON.parse(readFileSync(resolve(dirname(fileURLToPath(import.meta.url)), '../../../android/parity/whats-new.json'), 'utf8')) as Fixture

const releases = (versions: string[]): Release[] => versions.map((version) => ({ version, ...fixture.releases[version]! }))
const names = (items: Item[]) => items.map((i) => `${i.source} ${i.release.version}`)

describe('what is new on a device', () => {
  it.each(fixture.cases)('$name', ({ releases: versions, seen, card, list, earlier }) => {
    const news = newsOf([{ source: 'server', releases: releases(versions), seen }])
    expect(news.card && { version: news.card.item.release.version, title: news.card.title, text: news.card.text }).toEqual(card)
    expect(news.list.map((i) => i.release.version)).toEqual(list)
    expect(news.earlier.map((i) => i.release.version)).toEqual(earlier)
  })
})

describe('in the Mac app, which has a list of its own', () => {
  const both = (server: string | null, mac: string | null) =>
    newsOf([
      { source: 'server', releases: releases(['0.9.0', '0.8.0']), seen: server },
      { source: 'mac', releases: releases(['0.10.0', '0.9.1']), seen: mac },
    ])

  it('one card tells of both, the server first', () => {
    const { card, list, earlier } = both('0.8.0', '0.9.1')
    expect([card?.item.source, card?.title, card?.text]).toEqual(['server', 'Saved views', 'and 2 more changes'])
    expect(names(list)).toEqual(['server 0.9.0', 'mac 0.10.0'])
    expect(names(earlier)).toEqual(['server 0.8.0', 'mac 0.9.1'])
  })

  it('a new app alone has the card, and the list is of the app', () => {
    const { card, list } = both('0.9.0', '0.9.1')
    expect([card?.item.source, card?.title, card?.text]).toEqual(['mac', 'Templates', 'Start an issue from one.'])
    expect(names(list)).toEqual(['mac 0.10.0'])
  })

  it('with nothing new the list has the newest of each', () => {
    const { card, list } = both('0.9.0', '0.10.0')
    expect(card).toBeNull()
    expect(names(list)).toEqual(['server 0.9.0', 'mac 0.10.0'])
  })
})
