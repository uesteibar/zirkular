import { describe, expect, it } from 'vitest'
import { plainText } from './plainText'

const names: Record<string, string> = { m_1: 'Tenex', p_1: 'Zirkular' }

describe('plainText', () => {
  it('reads a comment as one line: marks gone, a mention as @Name, an unknown one as its id', () => {
    const body = '**Can** you check *this*?\n\n- `ZIR-4` and [the docs](https://example.test)\n\n@{m_1} and @{m_9} in @{p_1}'
    expect(plainText(body, (id) => names[id])).toBe('Can you check this? ZIR-4 and the docs @Tenex and @m_9 in @Zirkular')
  })

  it('reads what is nested under list items too', () => {
    expect(plainText('- [ ] a\n  - b\n    1. c\n- [ ] d', () => undefined)).toBe('a b c d')
  })
})

describe('plainText of a table', () => {
  it('reads the words of the cells, without pipes or dashes', () => {
    const body = 'Projects:\n| Key | Owner |\n|:--|--:|\n| `ADA` | @{m_1} |\n| x \\| y |  |'
    expect(plainText(body, (id) => names[id])).toBe('Projects: Key Owner ADA @Tenex x | y')
  })
})
