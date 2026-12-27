import { useEffect, useState } from 'react'
import type { Notifications, NotificationsPatch } from '../api'
import { readBrowserPush, turnOffBrowserPush, turnOnBrowserPush, whyUnsupported, type BrowserPush, type Unsupported } from '../push/browser'
import { inDesktopApp, readDesktopNotifications, switchDesktopNotifications, type DesktopNotifications } from '../push/desktop'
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

/** `loading` while the desktop app is asked. */
type Computer = DesktopNotifications | 'loading'

/** What the computer row says under its name, inside the desktop app. */
function computerNote(computer: Computer): string {
  if (computer === 'loading') return 'Checking this computer…'
  switch (computer.state) {
    case 'on':
      return 'On: this computer shows a notification for each issue that needs you, while Zirkular is open.'
    case 'blocked':
      return 'Blocked by macOS. To allow it, open System Settings, Notifications, Zirkular, and turn on Allow notifications.'
    case 'unavailable':
      return computer.reason
    default:
      return 'Off.'
  }
}

/** The row for this device: this browser, or this computer inside the desktop app. */
function deviceRow(browser: BrowserPush | 'loading', why: Unsupported | null, computer: Computer | null) {
  if (computer) {
    return {
      label: 'Notifications on this computer',
      on: computer !== 'loading' && computer.state === 'on',
      fixed: computer === 'loading' || computer.state === 'blocked' || computer.state === 'unavailable',
      note: computerNote(computer),
    }
  }
  return {
    label: 'Notifications on this browser',
    on: browser === 'on',
    fixed: browser === 'loading' || browser === 'blocked' || browser === 'unsupported',
    note: browserNote(browser, why),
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
  /** Set inside a desktop app that shows notifications: it takes the browser's place. */
  computer: Computer | null
  /** Why the switch of this browser or computer did not move. */
  browserProblem: string | null
  /** A change of this browser or computer is on its way. */
  busy: boolean
  onSwitch: (on: boolean) => void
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

/** The Notifications section: this device, what to notify, quiet hours. */
export function NotificationsView(p: NotificationsViewProps) {
  const { settings } = p
  const quiet = settings?.quiet
  const device = deviceRow(p.browser, p.why, p.computer)
  return (
    <div className="box">
      <div className="box-h">Notifications</div>
      <div className="nf-browser">
        <Icon name="bell" size="sm" />
        <div className="nf-text">
          <Switch
            label={device.label}
            on={device.on}
            disabled={p.busy || device.fixed}
            onChange={() => p.onSwitch(!device.on)}
            className="nf-switch nf-head"
          />
          <div className="nf-note">{device.note}</div>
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
          <Switch className={ROW} label="Due times" on={settings.due ?? true} onChange={() => p.onChange({ due: !(settings.due ?? true) })} />
          <div className="nf-sub">Quiet hours</div>
          <Switch className={ROW} label="Hold notifications during quiet hours" on={quiet.enabled} onChange={() => p.onChange({ quiet: { enabled: !quiet.enabled } })} />
          {quiet.enabled && (
            <>
              <TimeField label="From" value={quiet.from} onChange={(from) => p.onChange({ quiet: { from } })} />
              <TimeField label="To" value={quiet.to} onChange={(to) => p.onChange({ quiet: { to } })} />
              <Switch className={ROW} label="Whole weekend" on={quiet.weekend} onChange={() => p.onChange({ quiet: { weekend: !quiet.weekend } })} />
              <div className="nf-note nf-foot">Times in {quiet.tz}.</div>
              <div className="nf-note nf-foot">Pushes in quiet hours wait until they end, except due times.</div>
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
  const [computer, setComputer] = useState<Computer | null>(() => (inDesktopApp() ? 'loading' : null))
  const [browserProblem, setBrowserProblem] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    resetNotificationSettings()
    void loadNotificationSettings()
    const off = followNotificationSettings()
    let live = true
    const readBrowser = () =>
      readBrowserPush({ refresh: true })
        .then((state) => live && setBrowser(state))
        .catch(() => live && setBrowser('off'))
    const read = () =>
      readDesktopNotifications().then((offered) => {
        if (!live) return
        setComputer(offered)
        if (!offered) void readBrowser()
      })
    void read()
    // Allowed in the system's settings meanwhile: seen as the window gets the focus back.
    const again = () => void read()
    if (inDesktopApp()) window.addEventListener('focus', again)
    return () => {
      live = false
      off()
      window.removeEventListener('focus', again)
    }
  }, [])

  const switchDevice = (on: boolean) => {
    setBusy(true)
    setBrowserProblem(null)
    if (computer) {
      switchDesktopNotifications(on)
        .then(setComputer)
        // The app answers a failure with its sentence.
        .catch((e) => setBrowserProblem(String(e)))
        .finally(() => setBusy(false))
      return
    }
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
      computer={computer}
      browserProblem={browserProblem}
      busy={busy}
      onSwitch={switchDevice}
      onChange={(change) => void saveNotificationSettings(change)}
    />
  )
}
