import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'
import { editDiff, type DiffRow } from './editDiff'

/* Shared with the phone's `EditDiffTest`: both are held to the same cases. */
const fixture = fileURLToPath(new URL('../../../../android/parity/description-diff.json', import.meta.url))
type Case = { name: string; before: string; after: string; rows: ('gap' | [string, string][])[] }
const { cases } = JSON.parse(readFileSync(fixture, 'utf8')) as { cases: Case[] }

const plain = (rows: DiffRow[]): Case['rows'] => rows.map((r) => (r === 'gap' ? r : r.map((p): [string, string] => [p.op, p.text])))

/** `n` words no other call with another `tag` shares. */
const words = (tag: string, n: number) => Array.from({ length: n }, (_, i) => tag + i).join(' ')

describe('what a description edit changed', () => {
  it.each(cases)('$name', ({ before, after, rows }) => {
    expect(plain(editDiff(before, after))).toEqual(rows)
  })

  it('shows a rewrite too big for the word diff as whole lines removed, then added', () => {
    const before = words('old', 4000)
    const after = words('new', 4000)
    expect(plain(editDiff(before, after))).toEqual([[['del', before], ['same', '\n'], ['add', after]]])
  })

  it('still finds the one changed line of a very long description', () => {
    const lines = Array.from({ length: 5000 }, (_, i) => `line ${i}`)
    const after = lines.map((l, i) => (i === 2500 ? 'line changed' : l))
    expect(plain(editDiff(lines.join('\n'), after.join('\n')))).toEqual([
      'gap',
      [['same', 'line 2499\nline '], ['del', '2500'], ['add', 'changed'], ['same', '\nline 2501']],
      'gap',
    ])
  })
})
