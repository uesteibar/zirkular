import { describe, expect, it } from 'vitest'
import type { AgentRequest, Block } from '../../replica/types'
import { blockers, forgetDraft, formatValue, initialDraft, isPrefixUnit, mayReopen, verdictOf, payloadOf, recalledDraft, REOPEN_WINDOW_MS, rememberDraft, summarize, type Draft } from './draft'

const ask = (blocks: Block[]): AgentRequest => ({
  id: 'r',
  issue_key: 'ZIR-1',
  from: 'a',
  to: 'u',
  title: 'q',
  blocks,
  state: 'pending',
  answer: null,
  created_at: 0,
})

const ttl = ask([
  { type: 'text', text: 'Context' },
  { type: 'number', id: 'ttl', label: 'TTL', unit: 's', min: 30, max: 3600, step: 30, suggested: 300 },
  { type: 'multi', id: 'where', options: [{ id: 'eu', label: 'EU' }, { id: 'us', label: 'US' }, { id: 'ap', label: 'Asia' }], min: 1, max: 2 },
])

const reply = ask([{ type: 'draft', id: 'reply', label: 'Reply', format: 'email', text: 'Hi Ana, we ship Friday.' }])

const deploy = ask([{ type: 'text', text: 'Migrates 3 tables' }, { type: 'approval', id: 'approval' }])

const pick = ask([
  { type: 'choice', id: 'db', options: [{ id: '1', label: 'Postgres' }, { id: '2', label: 'SQLite', recommended: true }] },
  { type: 'free_text', id: 'why' },
])

const optionalPick = ask([
  { type: 'choice', id: 'db', options: [{ id: '1', label: 'Postgres' }, { id: '2', label: 'SQLite', recommended: true }] },
  { type: 'free_text', id: 'note', label: 'Anything else you see (optional)', optional: true },
])

const set = (d: Draft, id: string, v: Draft['values'][string]): Draft => ({ ...d, values: { ...d.values, [id]: v } })

describe('initialDraft', () => {
  it('starts numbers at the suggested value, ranges at theirs or the whole scale, and drafts at the agent text', () => {
    expect(initialDraft(ttl).values.ttl).toEqual({ type: 'number', value: 300 })
    expect(initialDraft(ask([{ type: 'range', id: 'r', min: 0, max: 10 }])).values.r).toEqual({ type: 'range', min: 0, max: 10 })
    expect(initialDraft(ask([{ type: 'range', id: 'r', min: 0, max: 10, suggested: [2, 4] }])).values.r).toEqual({ type: 'range', min: 2, max: 4 })
    expect(initialDraft(reply).values.reply).toEqual({ type: 'draft', approved: true, text: 'Hi Ana, we ship Friday.' })
  })

  it('leaves a choice unset even with a recommendation: the human picks', () => {
    expect(initialDraft(pick).values.db).toBeUndefined()
  })
})

describe('blockers', () => {
  it('lists a multi-select below its minimum, and clears once enough are picked', () => {
    const d = initialDraft(ttl)
    expect(blockers(ttl, d)).toEqual(['where'])
    expect(blockers(ttl, set(d, 'where', { type: 'multi', options: ['eu'] }))).toEqual([])
  })

  it('needs at least one pick when the multi-select names no minimum', () => {
    const r = ask([{ type: 'multi', id: 'm', options: [{ id: '1', label: 'A' }, { id: '2', label: 'B' }] }])
    expect(blockers(r, set(initialDraft(r), 'm', { type: 'multi', options: [] }))).toEqual(['m'])
  })

  it('lists an unpicked choice and blank free text', () => {
    const d = set(initialDraft(pick), 'why', { type: 'free_text', text: '   ' })
    expect(blockers(pick, d)).toEqual(['db', 'why'])
  })

  it('has nothing to block once the human writes their own answer', () => {
    expect(blockers(ttl, { ...initialDraft(ttl), words: 'Use 10 minutes everywhere' })).toEqual([])
  })

  it('never blocks on an optional free text, blank or absent', () => {
    const unpicked = initialDraft(optionalPick)
    expect(blockers(optionalPick, unpicked)).toEqual(['db'])
    const picked = set(unpicked, 'db', { type: 'choice', option: '2' })
    expect(blockers(optionalPick, picked)).toEqual([])
    expect(blockers(optionalPick, set(picked, 'note', { type: 'free_text', text: '   ' }))).toEqual([])
  })

  it('still blocks on a required free text once the choice is picked', () => {
    const picked = set(initialDraft(pick), 'db', { type: 'choice', option: '1' })
    expect(blockers(pick, set(picked, 'why', { type: 'free_text', text: '  ' }))).toEqual(['why'])
  })
})

describe('payloadOf', () => {
  it('sends the words alone when the human wrote any, whatever the controls hold', () => {
    const d = set({ ...initialDraft(ttl), words: '  Use 10 minutes  ' }, 'where', { type: 'multi', options: ['eu'] })
    expect(payloadOf(ttl, d)).toEqual({ words: 'Use 10 minutes' })
  })

  it('sends one typed value per answer block, as the server records it: labels in, picks in listed order, text trimmed', () => {
    const d = set(set(initialDraft(pick), 'db', { type: 'choice', option: '2' }), 'why', { type: 'free_text', text: ' Fewer moving parts ' })
    expect(payloadOf(pick, d)).toEqual({
      values: { db: { type: 'choice', option: '2', label: 'SQLite' }, why: { type: 'free_text', text: 'Fewer moving parts' } },
    })
    const m = set(initialDraft(ttl), 'where', { type: 'multi', options: ['ap', 'eu'] })
    expect(payloadOf(ttl, m).values!.where).toEqual({ type: 'multi', options: ['eu', 'ap'], labels: ['EU', 'Asia'] })
  })

  it('omits a blank optional free text and includes a written one trimmed', () => {
    const picked = set(initialDraft(optionalPick), 'db', { type: 'choice', option: '2' })
    const onlyPick = { values: { db: { type: 'choice', option: '2', label: 'SQLite' } } }
    expect(payloadOf(optionalPick, picked)).toEqual(onlyPick)
    expect(payloadOf(optionalPick, set(picked, 'note', { type: 'free_text', text: '  \n\t ' }))).toEqual(onlyPick)
    expect(payloadOf(optionalPick, set(picked, 'note', { type: 'free_text', text: ' Fewer moving parts ' }))).toEqual({
      values: { db: { type: 'choice', option: '2', label: 'SQLite' }, note: { type: 'free_text', text: 'Fewer moving parts' } },
    })
  })

  it('marks an edited draft as changed, and keeps the full text', () => {
    const d = set(initialDraft(reply), 'reply', { type: 'draft', approved: true, text: 'Hi Ana, we ship Monday.' })
    expect(payloadOf(reply, d)).toEqual({ values: { reply: { type: 'draft', approved: true, text: 'Hi Ana, we ship Monday.', changed: true } } })
  })
})

describe('approvals', () => {
  it('carry own words as the note of the decision, never as words alone', () => {
    const d = { ...initialDraft(deploy), words: ' After 18:00 please ' }
    expect(payloadOf(deploy, d, true)).toEqual({ values: { approval: { type: 'approval', approved: true, note: 'After 18:00 please' } } })
    expect(payloadOf(reply, { ...initialDraft(reply), words: 'Too formal' }, false)).toEqual({
      values: { reply: { type: 'draft', approved: false, text: 'Hi Ana, we ship Friday.', changed: false, note: 'Too formal' } },
    })
  })

  it('block nothing: Approve and Reject are the send', () => {
    expect(blockers(deploy, initialDraft(deploy))).toEqual([])
  })
})

describe('summarize', () => {
  it('reads each block in a few words', () => {
    const d = set(initialDraft(ttl), 'where', { type: 'multi', options: ['eu', 'ap'] })
    expect(summarize(ttl, payloadOf(ttl, d))).toBe('300 s · EU, Asia')
  })

  it('puts a currency before the number', () => {
    const r = ask([{ type: 'range', id: 'b', unit: '€', min: 0, max: 5000, suggested: [1000, 2500] }])
    expect(summarize(r, payloadOf(r, initialDraft(r)))).toBe('€1,000–€2,500')
  })

  it('says how many places an approved draft changed', () => {
    const d = set(initialDraft(reply), 'reply', { type: 'draft', approved: true, text: 'Hello Ana, we ship Monday.' })
    expect(summarize(reply, payloadOf(reply, d))).toBe('Approved with 2 changes')
    expect(summarize(reply, payloadOf(reply, initialDraft(reply), true))).toBe('Approved as written')
  })

  it('reads own words as they were written', () => {
    expect(summarize(pick, { words: 'Neither, use DuckDB' })).toBe('Neither, use DuckDB')
  })

  it('reads only what was answered, leaving out a blank optional free text', () => {
    const picked = set(initialDraft(optionalPick), 'db', { type: 'choice', option: '2' })
    expect(summarize(optionalPick, payloadOf(optionalPick, picked))).toBe('SQLite')
    const written = set(picked, 'note', { type: 'free_text', text: ' Fewer moving parts ' })
    expect(summarize(optionalPick, payloadOf(optionalPick, written))).toBe('SQLite · Fewer moving parts')
  })
})

describe('mayReopen', () => {
  const answer = { words: 'Yes', at: 1000, by: 'u' }

  it('lets the human who answered take it back within the window', () => {
    expect(mayReopen(answer, 'u', 1000 + REOPEN_WINDOW_MS - 1)).toBe(true)
    expect(mayReopen(answer, 'u', 1000 + REOPEN_WINDOW_MS)).toBe(false)
  })

  it('leaves alone an answer by someone else, or one the agent recorded from elsewhere', () => {
    expect(mayReopen(answer, 'other', 1001)).toBe(false)
    expect(mayReopen({ ...answer, via: 'elsewhere' as const }, 'u', 1001)).toBe(false)
  })
})

describe('verdictOf', () => {
  it('is the yes or no of an approval or a draft', () => {
    expect(verdictOf({ values: { ok: { type: 'approval', approved: false } } })).toBe(false)
    expect(verdictOf({ values: { d: { type: 'draft', approved: true, text: 'x' } } })).toBe(true)
  })

  it('is nothing for an answer that decides nothing', () => {
    expect(verdictOf({ values: { c: { type: 'choice', option: 'a' } } })).toBeUndefined()
    expect(verdictOf({ words: 'Not now' })).toBeUndefined()
  })
})

describe('unit placement', () => {
  it('puts a currency before the number and any other unit after it, even a one-letter one', () => {
    expect([isPrefixUnit('€'), isPrefixUnit('s'), isPrefixUnit(undefined)]).toEqual([true, false, false])
    expect([formatValue(110, '€'), formatValue(2, 's'), formatValue(1500)]).toEqual(['€110', '2 s', '1,500'])
  })
})

describe('remembered drafts', () => {
  it('gives back what was typed for a request, and the starting draft once it is forgotten', () => {
    const typed: Draft = { ...initialDraft(pick), words: 'Only if it is cheap' }
    expect(recalledDraft(pick)).toEqual(initialDraft(pick))
    rememberDraft(pick.id, typed)
    expect(recalledDraft(pick)).toEqual(typed)
    forgetDraft(pick.id)
    expect(recalledDraft(pick)).toEqual(initialDraft(pick))
  })
})
