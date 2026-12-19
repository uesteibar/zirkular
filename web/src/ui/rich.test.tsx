import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it, vi } from 'vitest'
import { EMPTY_REPLICA } from '../replica/types'

vi.mock('../replica/store', () => ({ useReplica: (select: (s: { view: typeof EMPTY_REPLICA }) => unknown) => select({ view: EMPTY_REPLICA }) }))

const { Rich } = await import('./rich')

describe('a bare URL in rich text', () => {
  it('renders as an external link with the address as its text', () => {
    const html = renderToStaticMarkup(<Rich text="see https://x.test/a?x=1." />)
    expect(html).toContain('<a href="https://x.test/a?x=1" target="_blank" rel="noreferrer noopener">https://x.test/a?x=1</a>')
    expect(html).toContain('.</p>')
  })
})
