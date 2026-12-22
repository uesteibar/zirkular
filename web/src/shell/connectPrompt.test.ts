import { describe, expect, it } from 'vitest'
import { connectPrompt } from './connectPrompt'

const base = { workspace: 'My Home', address: 'https://zirkular.example', code: 'K7Q-2FM' }

describe('connectPrompt', () => {
  it('carries the address and the code, and derives the MCP and docs addresses from the address', () => {
    const p = connectPrompt(base)
    expect(p).toContain('https://zirkular.example/mcp')
    expect(p).toContain('https://zirkular.example/llms.txt')
    expect(p).toContain('K7Q-2FM')
  })

  it('says first which workspace to connect to, and where', () => {
    expect(connectPrompt(base).split('\n')[0]).toBe('Connect yourself to the My Home workspace on Zirkular at https://zirkular.example')
  })

  it('names the time the code stops working, as a clock time', () => {
    const expiresAt = new Date(2026, 0, 5, 10, 42).getTime()
    expect(connectPrompt({ ...base, expiresAt })).toContain('expires at 10:42.')
  })

  it('says how long a code lasts while the expiry is not known yet', () => {
    expect(connectPrompt(base)).toContain('expires in 10 minutes.')
  })

  it('asks for an avatar image and gives its size limit', () => {
    const p = connectPrompt(base)
    expect(p).toContain('avatar_image')
    expect(p).toContain('32 KB')
  })

  it('offers zk-auto as an optional last step before the code expiry line', () => {
    const p = connectPrompt(base)
    expect(p).toContain('tools/zk-auto/README.md')
    expect(p).toContain('Optional')
    expect(p.indexOf('zk-auto')).toBeLessThan(p.indexOf('The code works once'))
  })
})
