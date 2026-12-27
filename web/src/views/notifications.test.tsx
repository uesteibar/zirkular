import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import type { Notifications } from '../api'
import { NotificationsView, type NotificationsViewProps } from './Notifications'

const SETTINGS: Notifications = {
  requests: true,
  mentions: false,
  replies: true,
  due: true,
  quiet: { enabled: false, from: '22:00', to: '08:00', weekend: false, tz: 'Europe/Madrid' },
}
const noop = () => {}
const render = (over: Partial<NotificationsViewProps> = {}) =>
  renderToStaticMarkup(
    <NotificationsView
      settings={SETTINGS}
      problem={null}
      saveProblem={null}
      browser="off"
      why={null}
      computer={null}
      browserProblem={null}
      busy={false}
      onSwitch={noop}
      onChange={noop}
      {...over}
    />,
  )
const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ')
/** The switch with this label: whether it is on, and whether it can be used. */
function switchOf(html: string, label: string) {
  const button = html.split('<button').find((b) => b.includes(`<span>${label}</span>`))
  if (!button) throw new Error(`no switch "${label}"`)
  return { on: button.includes('aria-checked="true"'), disabled: /^[^>]*\sdisabled/.test(button) }
}

describe('notifications on this browser', () => {
  it('is on or off as the browser is', () => {
    expect(switchOf(render({ browser: 'on' }), 'Notifications on this browser')).toEqual({ on: true, disabled: false })
    expect(switchOf(render({ browser: 'off' }), 'Notifications on this browser')).toEqual({ on: false, disabled: false })
  })

  it('says how to allow it when the browser blocks it, and cannot be turned on', () => {
    const html = render({ browser: 'blocked' })
    expect(switchOf(html, 'Notifications on this browser')).toEqual({ on: false, disabled: true })
    expect(text(html)).toContain('Blocked by this browser')
    expect(text(html)).toContain('site settings')
  })

  it('says why a browser cannot do it, differently outside a secure connection', () => {
    const missing = render({ browser: 'unsupported', why: 'missing' })
    const insecure = render({ browser: 'unsupported', why: 'insecure' })
    expect(switchOf(missing, 'Notifications on this browser').disabled).toBe(true)
    expect(text(missing)).toContain('does not support push notifications')
    expect(text(insecure)).toContain('secure connection')
    expect(text(insecure)).not.toContain('does not support')
  })

  it('waits while it checks, and while a change is on its way', () => {
    expect(switchOf(render({ browser: 'loading' }), 'Notifications on this browser').disabled).toBe(true)
    expect(switchOf(render({ browser: 'off', busy: true }), 'Notifications on this browser').disabled).toBe(true)
  })

  it('shows what went wrong turning it on, as an alert', () => {
    const html = render({ browserProblem: 'The push service refused' })
    expect(html).toMatch(/role="alert"[^>]*>[^<]*The push service refused/)
  })
})

describe('the Due times switch', () => {
  it('comes after Replies, and is on or off as the server says', () => {
    const html = render()
    expect(html.indexOf('<span>Due times</span>')).toBeGreaterThan(html.indexOf('<span>Replies</span>'))
    expect(switchOf(html, 'Due times')).toEqual({ on: true, disabled: false })
    expect(switchOf(render({ settings: { ...SETTINGS, due: false } }), 'Due times').on).toBe(false)
  })

  it('reads as on when an older server says nothing of it', () => {
    const { due: _, ...old } = SETTINGS
    expect(switchOf(render({ settings: old }), 'Due times').on).toBe(true)
  })
})

describe('notifications on this computer, inside the desktop app', () => {
  const LABEL = 'Notifications on this computer'

  it('takes the place of the browser row, and nothing else changes', () => {
    const html = render({ computer: { state: 'on' } })
    expect(text(html)).not.toContain('this browser')
    expect(switchOf(html, LABEL)).toEqual({ on: true, disabled: false })
    expect(switchOf(html, 'Requests to me').on).toBe(true)
  })

  it('says it works while Zirkular is open', () => {
    expect(text(render({ computer: { state: 'on' } }))).toContain(
      'On: this computer shows a notification for each issue that needs you, while Zirkular is open.',
    )
  })

  it('can be turned on when it is off', () => {
    const html = render({ computer: { state: 'off' } })
    expect(switchOf(html, LABEL)).toEqual({ on: false, disabled: false })
    expect(html).toContain('<div class="nf-note">Off.</div>')
  })

  it('says where to allow it when macOS blocks it, and cannot be turned on', () => {
    const html = render({ computer: { state: 'blocked' } })
    expect(switchOf(html, LABEL)).toEqual({ on: false, disabled: true })
    expect(text(html)).toContain(
      'Blocked by macOS. To allow it, open System Settings, Notifications, Zirkular, and turn on Allow notifications.',
    )
  })

  it('gives the app\'s reason when it cannot be done', () => {
    const html = render({ computer: { state: 'unavailable', reason: 'No notification service answers on this computer.' } })
    expect(switchOf(html, LABEL)).toEqual({ on: false, disabled: true })
    expect(text(html)).toContain('No notification service answers on this computer.')
  })

  it('waits while it asks the app, and while a change is on its way', () => {
    expect(switchOf(render({ computer: 'loading' }), LABEL).disabled).toBe(true)
    expect(switchOf(render({ computer: { state: 'off' }, busy: true }), LABEL).disabled).toBe(true)
  })
})

describe('what to notify', () => {
  it('has one switch per kind, set as the server has it', () => {
    const html = render()
    expect(switchOf(html, 'Requests to me').on).toBe(true)
    expect(switchOf(html, 'Mentions').on).toBe(false)
    expect(switchOf(html, 'Replies').on).toBe(true)
  })

  it('says once that it holds on all devices', () => {
    expect(text(render()).match(/on all your devices/g)).toHaveLength(1)
  })
})

describe('quiet hours', () => {
  it('shows only the switch while they are off', () => {
    const html = render()
    expect(switchOf(html, 'Hold notifications during quiet hours').on).toBe(false)
    expect(html).not.toContain('type="time"')
    expect(text(html)).not.toContain('Whole weekend')
  })

  it('shows From, To, the weekend and the zone once they are on', () => {
    const html = render({ settings: { ...SETTINGS, quiet: { ...SETTINGS.quiet, enabled: true, from: '23:30', weekend: true } } })
    expect(switchOf(html, 'Hold notifications during quiet hours').on).toBe(true)
    expect(html).toMatch(/aria-label="From"[^>]*value="23:30"|value="23:30"[^>]*aria-label="From"/)
    expect(html).toMatch(/aria-label="To"[^>]*value="08:00"|value="08:00"[^>]*aria-label="To"/)
    expect(html.match(/type="time"/g)).toHaveLength(2)
    expect(switchOf(html, 'Whole weekend').on).toBe(true)
    expect(text(html)).toContain('Times in Europe/Madrid')
    expect(text(html)).toContain('wait until they end, except due times')
  })
})

describe('problems', () => {
  it('shows the server\'s words when it refuses a change', () => {
    const html = render({ saveProblem: 'quiet.to is "25:00"' })
    expect(html).toMatch(/role="alert"[^>]*>[^<]*quiet\.to is &quot;25:00&quot;/)
  })

  it('shows why the settings cannot load, and no switch for them', () => {
    const html = render({ settings: null, problem: 'Server unreachable' })
    expect(html).toContain('role="alert"')
    expect(text(html)).toContain('Server unreachable')
    expect(html).not.toContain('Requests to me')
  })

  it('waits quietly while the settings load', () => {
    const html = render({ settings: null })
    expect(html).not.toContain('Requests to me')
    expect(html).not.toContain('role="alert"')
  })
})
