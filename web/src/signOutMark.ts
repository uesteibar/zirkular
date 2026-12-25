/**
 * A sign-out the server has not heard yet. The session cookie is HttpOnly, so only the
 * server can take it away: until it has, this device stays signed out and says so to the
 * server first. Kept in localStorage, which the clearing of the caches leaves alone.
 */
import { api } from './api'
import { remember, stored } from './ui/state'

const KEY = 'zk-sign-out-pending'
const PENDING = '1'

export const signOutPending = () => stored(KEY, '') === PENDING
export const markSignOut = () => remember(KEY, PENDING)
/** The server heard it, or someone signed in again. */
export const clearSignOut = () => remember(KEY, '')

let sending: Promise<boolean> | null = null

/** Tells the server, once at a time. True when it heard. */
export function sendSignOut(): Promise<boolean> {
  sending ??= api
    .logout()
    .then(
      () => (clearSignOut(), true),
      () => false,
    )
    .finally(() => (sending = null))
  return sending
}

/** Before a new session is made: a logout answered after it would take the new cookie away. */
export const settleSignOut = async () => void (signOutPending() && (await sendSignOut()))

/** Calls `then` when another tab signs out. Returns how to stop. */
export function onSignOutElsewhere(then: () => void): () => void {
  if (typeof window === 'undefined') return () => {}
  const heard = (e: StorageEvent) => {
    if (e.key === KEY && e.newValue === PENDING) then()
  }
  window.addEventListener('storage', heard)
  return () => window.removeEventListener('storage', heard)
}
