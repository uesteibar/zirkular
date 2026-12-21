import { createHash } from 'node:crypto'
import { readFileSync, writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'
import { applyEvent, fromSnapshot } from './reducer'
import { EMPTY_REPLICA, type LogEvent, type Replica, type Snapshot } from './types'

/*
 * The phone's reducer (android/.../replica/Reducer.kt) must give what this one gives. Both read the same
 * recorded log (android/parity/seed.py made it on a throwaway server) and are held to the same file,
 * `expected.json`: this test wrote it from the web's reducer, and the Kotlin `ParityTest` compares its own
 * result to it. So a change to this reducer that the phone does not follow fails one of the two.
 *
 * To write the file again after a deliberate change: ZK_PARITY_WRITE=1 npx vitest run src/replica/parity.test.ts
 */

const fixture = (name: string) => fileURLToPath(new URL(`../../../android/parity/${name}`, import.meta.url))
const read = <T>(name: string) => JSON.parse(readFileSync(fixture(name), 'utf8')) as T

const EXPECTED = 'expected.json'
const WRITE = process.env.ZK_PARITY_WRITE === '1'

/** Fields of a snapshot row the server computes at read time and neither replica keeps. */
const READ_TIME_ONLY = new Set(['stale'])

/**
 * What only the web keeps so far: the phone's reducer gains recurrences in ZIR-174, which drops this and writes
 * `expected.json` again. The recorded log has no recurrence event, so this leaves out an empty map and nothing else.
 */
const WEB_ONLY = 'recurrences'

type Json = null | boolean | number | string | Json[] | { [key: string]: Json }

/** The state as both sides can write it: no null or absent member, keys in order. Lists keep their order. */
function normal(value: unknown): Json {
  if (Array.isArray(value)) return value.map((v) => normal(v))
  if (value !== null && typeof value === 'object') {
    const out: { [key: string]: Json } = {}
    for (const key of Object.keys(value).sort()) {
      const v = (value as Record<string, unknown>)[key]
      if (v !== null && v !== undefined) out[key] = normal(v)
    }
    return out
  }
  return value as Json
}

const CONTROL = /[\u0000-\u001f"\\]/g
const quoted = (s: string) =>
  `"${s.replace(CONTROL, (c) => (c === '"' || c === '\\' ? `\\${c}` : `\\u${c.charCodeAt(0).toString(16).padStart(4, '0')}`))}"`

/** One spelling of a normal value, the same in Kotlin: what the digests are taken of. */
function canonical(v: Json): string {
  if (v === null) return 'null'
  if (typeof v === 'string') return quoted(v)
  if (typeof v !== 'object') return String(v)
  if (Array.isArray(v)) return `[${v.map(canonical).join(',')}]`
  return `{${Object.keys(v)
    .map((k) => `${quoted(k)}:${canonical(v[k])}`)
    .join(',')}}`
}

const shared = ({ [WEB_ONLY]: _webOnly, ...rest }: Replica) => rest

const digest = (r: Replica) => createHash('sha256').update(canonical(normal(shared(r)))).digest('hex')

function withoutReadTimeFields(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(withoutReadTimeFields)
  if (value !== null && typeof value === 'object') {
    return Object.fromEntries(
      Object.entries(value)
        .filter(([k]) => !READ_TIME_ONLY.has(k))
        .map(([k, v]) => [k, withoutReadTimeFields(v)]),
    )
  }
  return value
}

/** What the web's reducer makes of the recorded log and of the recorded snapshot. */
function result() {
  const events = read<LogEvent[]>('recorded-log.json')
  const steps: string[] = []
  let state = EMPTY_REPLICA
  for (const e of events) {
    state = applyEvent(state, e)
    steps.push(digest(state))
  }
  const snapshot = fromSnapshot(withoutReadTimeFields(read<Snapshot>('recorded-snapshot.json')) as Snapshot)
  return { final: normal(shared(state)), snapshot: normal(shared(snapshot)), steps }
}

describe('parity with the phone', () => {
  it('reduces the recorded log and snapshot to the state the phone is held to', () => {
    const got = result()
    if (WRITE) writeFileSync(fixture(EXPECTED), `${JSON.stringify(got, null, 1)}\n`)
    const expected = read<ReturnType<typeof result>>(EXPECTED)
    expect(got.steps).toEqual(expected.steps)
    expect(got.final).toEqual(expected.final)
    expect(got.snapshot).toEqual(expected.snapshot)
  })
})
