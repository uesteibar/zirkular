import { useEffect, useState } from 'react'
import type { Notifications, NotificationsPatch } from '../api'
import { readBrowserPush, turnOffBrowserPush, turnOnBrowserPush, whyUnsupported, type BrowserPush, type Unsupported } from '../push/browser'
import { followNotificationSettings, loadNotificationSettings, resetNotificationSettings, saveNotificationSettings, useNotificationSettings } from '../push/settings'
import { Icon } from '../ui/icons'
import { Switch } from '../ui/Switch'

const ROW = 'nf-row nf-switch'

/** What the browser row says under its name, for each state. */
function browserNote(browser: BrowserPush | 'loading', why: Unsupported | null): string {
  switch (browser) {
    case 'on':
      return 'On: this browser shows a notification for each issue that needs you, even when Zirkular is closed.'
    case 'blocked':
      return 'Blocked by this browser. To allow it, open the site settings (the icon at the left of the address bar), set Notifications to Allow, and reload.'
    case 'unsupported':
      return why === 'insecure' ? 'Notifications need a secure connection (https).' : 'This browser does not support push notifications.'
    case 'loading':
      return 'Checking this browser…'
    default:
      return 'Off.'
  }
}

export type NotificationsViewProps = {
  settings: Notifications | null
  /** Why the settings could not load. */
  problem: string | null
  /** Why the last change was refused. */
  saveProblem: string | null
  browser: BrowserPush | 'loading'
  why: Unsupported | null
  browserProblem: string | null
  /** A change of this browser's subscription is on its way. */
  busy: boolean
  onBrowser: (on: boolean) => void
  onChange: (change: NotificationsPatch) => void
}

function TimeField({ label, value, onChange }: { label: string; value: string; onChange: (v: string) => void }) {
  return (
    <div className="nf-row">
      <span>{label}</span>
      <input className="nf-time" type="time" aria-label={label} value={value} onChange={(e) => e.target.value && onChange(e.target.value)} />
    </div>
  )
}

/** The Notifications section: this browser, what to notify, quiet hours. */
export function NotificationsView(p: NotificationsViewProps) {
  const { settings, browser } = p
  const quiet = settings?.quiet
  return (
    <div className="box">
      <div className="box-h">Notifications</div>
      <div className="nf-browser">
        <Icon name="bell" size="sm" />
        <div className="nf-text">
          <Switch
            label="Notifications on this browser"
            on={browser === 'on'}
            disabled={p.busy || browser === 'loading' || browser === 'blocked' || browser === 'unsupported'}
            onChange={() => p.onBrowser(browser !== 'on')}
            className="nf-switch nf-head"
          />
          <div className="nf-note">{browserNote(browser, p.why)}</div>
        </div>
      </div>
      {p.browserProblem && (
        <div className="nf-note nf-error" role="alert">
          {p.browserProblem}
        </div>
      )}
      {p.problem && (
        <div className="list-foot" role="alert">
          {p.problem}
        </div>
      )}
      {settings && quiet && (
        <>
          <div className="nf-sub">
            What to notify <span>on all your devices</span>
          </div>
          <Switch className={ROW} label="Requests to me" on={settings.requests} onChange={() => p.onChange({ requests: !settings.requests })} />
          <Switch className={ROW} label="Mentions" on={settings.mentions} onChange={() => p.onChange({ mentions: !settings.mentions })} />
          <Switch className={ROW} label="Replies" on={settings.replies} onChange={() => p.onChange({ replies: !settings.replies })} />
          <div className="nf-sub">Quiet hours</div>
          <Switch className={ROW} label="Hold notifications during quiet hours" on={quiet.enabled} onChange={() => p.onChange({ quiet: { enabled: !quiet.enabled } })} />
          {quiet.enabled && (
            <>
              <TimeField label="From" value={quiet.from} onChange={(from) => p.onChange({ quiet: { from } })} />
              <TimeField label="To" value={quiet.to} onChange={(to) => p.onChange({ quiet: { to } })} />
              <Switch className={ROW} label="Whole weekend" on={quiet.weekend} onChange={() => p.onChange({ quiet: { weekend: !quiet.weekend } })} />
              <div className="nf-note nf-foot">Times in {quiet.tz}.</div>
              <div className="nf-note nf-foot">Pushes in quiet hours wait until they end.</div>
            </>
          )}
        </>
      )}
      {p.saveProblem && (
        <div className="nf-note nf-error" role="alert">
          {p.saveProblem}
        </div>
      )}
    </div>
  )
}

const messageOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback)

/** The Notifications section of your own profile. */
export function NotificationsSection() {
  const { settings, problem, saveProblem } = useNotificationSettings()
  const [browser, setBrowser] = useState<BrowserPush | 'loading'>('loading')
  const [browserProblem, setBrowserProblem] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    resetNotificationSettings()
    void loadNotificationSettings()
    const off = followNotificationSettings()
    let live = true
    readBrowserPush({ refresh: true })
      .then((state) => live && setBrowser(state))
      .catch(() => live && setBrowser('off'))
    return () => {
      live = false
      off()
    }
  }, [])

  const switchBrowser = (on: boolean) => {
    setBusy(true)
    setBrowserProblem(null)
    ;(on ? turnOnBrowserPush() : turnOffBrowserPush())
      .then(setBrowser)
      .catch((e) => {
        setBrowserProblem(messageOf(e, 'Could not change notifications on this browser'))
        return readBrowserPush().then(setBrowser)
      })
      .catch(() => setBrowser('off'))
      .finally(() => setBusy(false))
  }

  return (
    <NotificationsView
      settings={settings}
      problem={problem}
      saveProblem={saveProblem}
      browser={browser}
      why={whyUnsupported()}
      browserProblem={browserProblem}
      busy={busy}
      onBrowser={switchBrowser}
      onChange={(change) => void saveNotificationSettings(change)}
    />
  )
}
