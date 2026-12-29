import { describe, expect, it } from 'vitest'
import type { AgentRequest, Block } from '../../replica/types'
import { appName, kindOf, mediaOf } from './kind'

const req = (blocks: Block[]): AgentRequest => ({
  id: 'r1',
  issue_key: 'ZIR-1',
  from: 'tenex',
  to: 'unai',
  title: 'Pick one',
  blocks,
  state: 'pending',
  answer: null,
  created_at: 0,
})

describe('appName', () => {
  it('is the name the agent gave, else the main label of the domain', () => {
    expect(appName({ domain: 'mail.google.com', name: 'Gmail' })).toBe('Gmail')
    expect(appName({ domain: 'www.figma.com' })).toBe('Figma')
    expect(appName({ domain: 'wiki.internal' })).toBe('Wiki')
  })
})

describe('kindOf', () => {
  it('names the answer asked for from the first answer block', () => {
    expect(kindOf(req([{ type: 'draft', id: 'd', text: 'Hi', format: 'email' }])).label).toBe('Approve email')
    expect(kindOf(req([{ type: 'approval', id: 'a' }])).label).toBe('Approve')
    expect(kindOf(req([{ type: 'variants', id: 'v', options: [{ id: '1', label: 'One', demo: 'att1' }] }])).label).toBe('Try and pick')
    expect(kindOf(req([{ type: 'variants', id: 'v', options: [{ id: '1', label: 'One', image: 'att1' }] }])).label).toBe('Pick a design')
    expect(kindOf(req([{ type: 'range', id: 'n', min: 0, max: 10 }])).label).toBe('Set a value')
    expect(kindOf(req([{ type: 'free_text', id: 't' }])).label).toBe('Answer')
  })

  it('calls a choice next to an A/B comparison a comparison', () => {
    const compare: Block = { type: 'compare', a: { label: 'Now', attachment: 'x' }, b: { label: 'New', attachment: 'y' } }
    expect(kindOf(req([compare, { type: 'choice', id: 'c', options: [] }])).label).toBe('Compare')
    expect(kindOf(req([{ type: 'choice', id: 'c', options: [] }])).label).toBe('Choose')
  })
})

describe('mediaOf', () => {
  it('lists what there is to look at: pictures, comparisons and demos in order, then the designs to pick', () => {
    const r = req([
      { type: 'text', text: 'Read this' },
      { type: 'image', attachment: 'img', caption: 'Today' },
      { type: 'demo', attachment: 'demo', title: 'Checkout', frame: 'phone' },
      { type: 'variants', id: 'v', options: [{ id: 'a', label: 'Calm', image: 'pa' }, { id: 'b', label: 'Bold', demo: 'db', image: 'pb' }, { id: 'c', label: 'Plain' }] },
    ])
    expect(mediaOf(r)).toEqual([
      { key: 'v1', kind: 'image', label: 'Today', attachment: 'img' },
      { key: 'v2', kind: 'demo', label: 'Checkout', attachment: 'demo', frame: 'phone' },
      { key: 'o:v:a', kind: 'image', label: 'Calm', attachment: 'pa' },
      { key: 'o:v:b', kind: 'demo', label: 'Bold', attachment: 'db', frame: 'desktop', option: 'b' },
    ])
  })

  it('opens a design demo at the width it was made for', () => {
    const r = req([{ type: 'variants', id: 'v', options: [{ id: 'a', label: 'Steps', demo: 'da', frame: 'phone' }, { id: 'b', label: 'List', demo: 'db' }] }])
    expect(mediaOf(r).map(m => m.kind === 'demo' && m.frame)).toEqual(['phone', 'desktop'])
  })

  it('pages through the designs in the order the cards show them, the recommended one first', () => {
    const r = req([{ type: 'variants', id: 'v', options: [{ id: 'a', label: 'Calm', image: 'pa' }, { id: 'b', label: 'Ghost', image: 'pb', recommended: true }, { id: 'c', label: 'Stats', image: 'pc' }] }])
    expect(mediaOf(r).map((m) => m.label)).toEqual(['Ghost', 'Calm', 'Stats'])
  })
})
