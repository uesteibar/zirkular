import { create } from 'zustand'
import { api, type Notifications, type NotificationsPatch } from '../api'
import { KIND } from '../replica/reducer'
import { onLogEvents } from '../replica/store'

type SettingsState = {
  /** Null until the first load answers. */
  settings: Notifications | null
  /** Why the settings could not load. */
  problem: string | null
  /** Why the last change was refused: the server's own words. */
  saveProblem: string | null
}

const EMPTY: SettingsState = { settings: null, problem: null, saveProblem: null }

export const useNotificationSettings = create<SettingsState>(() => EMPTY)

/** The last settings the server confirmed. A refused change goes back to them. */
let confirmed: Notifications | null = null
/** Saves on their way. While any is, the screen shows what the person set, not what the log last said. */
let saving = 0

const messageOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback)

export const browserZone = () => Intl.DateTimeFormat().resolvedOptions().timeZone

const merge = (s: Notifications, { quiet, ...rest }: NotificationsPatch): Notifications => ({
  ...s,
  ...rest,
  quiet: { ...s.quiet, ...quiet },
})

export function resetNotificationSettings() {
  confirmed = null
  saving = 0
  useNotificationSettings.setState(EMPTY)
}

export async function loadNotificationSettings() {
  try {
    const settings = await api.notifications()
    confirmed = settings
    useNotificationSettings.setState({ settings, problem: null })
  } catch (e) {
    useNotificationSettings.setState({ problem: messageOf(e, 'Could not load your notification settings') })
  }
}

/** Shows the change at once and saves it. The time zone of this browser goes with every save, so quiet hours stay in the zone the person is in. */
export async function saveNotificationSettings(change: NotificationsPatch, zone = browserZone()) {
  const before = useNotificationSettings.getState().settings
  if (!before) return
  useNotificationSettings.setState({ settings: merge(before, change), saveProblem: null })
  saving++
  try {
    const settings = await api.updateNotifications({ ...change, quiet: { ...change.quiet, tz: zone } })
    confirmed = settings
    if (saving === 1) useNotificationSettings.setState({ settings })
  } catch (e) {
    if (saving === 1 && confirmed) useNotificationSettings.setState({ settings: confirmed })
    useNotificationSettings.setState({ saveProblem: messageOf(e, 'Could not save that') })
  } finally {
    saving--
  }
}

/** Keeps the section in step with the settings saved from another tab or device. */
export function followNotificationSettings(): () => void {
  return onLogEvents((events) => {
    for (const e of events) {
      if (e.kind !== KIND.notificationsUpdated || !e.payload) continue
      confirmed = e.payload as Notifications
      if (!saving) useNotificationSettings.setState({ settings: confirmed })
    }
  })
}
