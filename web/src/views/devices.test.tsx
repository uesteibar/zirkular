import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import type { Device } from '../api'
import { DeviceList } from './Devices'

const NOW = 10_000_000_000
const MIN = 60_000
const phone = (id: string, name: string, usedAgo: number): Device => ({
  id,
  name,
  platform: 'android',
  created_at: NOW - 30 * 24 * 60 * MIN,
  last_used_at: NOW - usedAgo,
  current: false,
})
const render = (devices: Device[] | null, problem: string | null = null) =>
  renderToStaticMarkup(<DeviceList devices={devices} problem={problem} now={NOW} onRevoke={() => {}} />)
const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ')

describe('the device list', () => {
  it('lists each phone in the order the server gives, with its platform and last use, and a revoke', () => {
    const html = render([phone('d_1', 'Pixel 10 Pro', 3 * 60 * MIN), phone('d_2', 'Galaxy Tab', 10_000)])
    const shown = text(html)
    expect(shown).toContain('Pixel 10 Pro Android · last used 3h ago')
    expect(shown).toContain('Galaxy Tab Android · last used just now')
    expect(shown.indexOf('Pixel 10 Pro')).toBeLessThan(shown.indexOf('Galaxy Tab'))
    expect(html.match(/>Revoke</g)).toHaveLength(2)
  })

  it('says so when there is no phone yet', () => {
    expect(text(render([]))).toContain('No phones signed in yet.')
  })

  it('waits quietly while loading and shows why when the list cannot load', () => {
    expect(text(render(null))).not.toContain('No phones')
    expect(render(null, 'Server unreachable')).toContain('role="alert"')
    expect(text(render(null, 'Server unreachable'))).toContain('Server unreachable')
  })
})
