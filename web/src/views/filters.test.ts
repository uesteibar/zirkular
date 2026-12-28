import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { afterAll, beforeAll, describe, expect, it } from 'vitest'
import type { Issue, IssueLink, ViewDisplay, ViewFilter } from '../replica/types'
import { inView, sameFilters, toggleValue, withoutField, withOp } from './filters'

type Parity = {
  now: number
  zone: string
  reader: string
  issues: Issue[]
  links: IssueLink[]
  cases: { name: string; filters: ViewFilter[]; display: ViewDisplay; keys: string[] }[]
}

const parity = JSON.parse(readFileSync(fileURLToPath(new URL('../../../android/parity/view-filters.json', import.meta.url)), 'utf8')) as Parity

/** The same list holds the server and the phone to one rule. */
describe('the issues a view holds', () => {
  const home = process.env.TZ
  beforeAll(() => void (process.env.TZ = parity.zone))
  afterAll(() => {
    if (home === undefined) delete process.env.TZ
    else process.env.TZ = home
  })

  it.each(parity.cases)('$name', ({ filters, display, keys }) => {
    const held = inView({ filters, ...display }, parity.links, { me: parity.reader, now: parity.now })
    expect(parity.issues.filter(held).map((i) => i.key)).toEqual(keys)
  })
})

it('keeps a label called "None" apart from no label', () => {
  const [labeled] = parity.issues
  const bare = { filters: [{ field: 'label', op: 'is', values: ['none'] } as ViewFilter], canceled: false, sub_issues: true }
  expect(inView(bare, [], { me: 'u1', now: 0 })({ ...labeled!, labels: ['None'] })).toBe(false)
})

const is = (field: ViewFilter['field'], ...values: string[]): ViewFilter => ({ field, op: 'is', values })

describe('changing a list of filters', () => {
  it('ticks a value into the filter of its field, or into a new one at the end', () => {
    const one = toggleValue([is('label', 'bug')], 'status', 'todo')
    expect(one).toEqual([is('label', 'bug'), is('status', 'todo')])
    expect(toggleValue(one, 'label', 'ui')).toEqual([is('label', 'bug', 'ui'), is('status', 'todo')])
  })

  it('takes the filter away with its last value', () => {
    expect(toggleValue([is('label', 'bug', 'ui')], 'label', 'bug')).toEqual([is('label', 'ui')])
    expect(toggleValue([is('label', 'ui'), is('due', 'today')], 'label', 'ui')).toEqual([is('due', 'today')])
  })

  it('switches is and is not, and takes a filter out, leaving the others', () => {
    const list = [is('label', 'bug'), is('due', 'today')]
    expect(withOp(list, 'label', 'is_not')).toEqual([{ ...is('label', 'bug'), op: 'is_not' }, is('due', 'today')])
    expect(withoutField(list, 'label')).toEqual([is('due', 'today')])
  })
})

describe('two lists of filters say the same', () => {
  it('whatever the order of the filters and of their values', () => {
    expect(sameFilters([is('label', 'a', 'b'), is('due', 'today')], [is('due', 'today'), is('label', 'b', 'a')])).toBe(true)
  })
  it.each([
    ['another value', [is('label', 'b')]],
    ['one value more', [is('label', 'a', 'b')]],
    ['the opposite', [{ ...is('label', 'a'), op: 'is_not' as const }]],
    ['another filter', [is('label', 'a'), is('due', 'today')]],
    ['none', []],
  ])('not with %s', (_, other) => expect(sameFilters([is('label', 'a')], other)).toBe(false))
})
