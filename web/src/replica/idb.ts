import type { Me } from '../api'
import type { Pictures } from '../push/pictures'
import type { PulseAnswer } from '../views/pulse/pulse'
import type { Replica } from './types'

const DB_NAME = 'zirkular'
const STORE = 'kv'
/** One replica is kept for each workspace, by its id: a slug can change, and go to another workspace. */
const keyOf = (workspace: string) => `replica:${workspace}`
/** The last answer of the Pulse, beside the replica: signing out clears both. */
const pulseKeyOf = (workspace: string) => `pulse:${workspace}`
/** The members' pictures for the service worker, which reads every key with this prefix (web/public/sw.js). */
const picturesKeyOf = (workspace: string) => `pictures:${workspace}`
/** Who was signed in, to open as them while the server cannot say. Not of one web build: a newer one reads it too. */
const ME_KEY = 'me'

/** The replica as last saved, and whose it is: a different sign-in or a fresh database must not reuse it. */
export type Cached = Saved & { replica: Replica }
export type CachedPulse = Saved & { answer: PulseAnswer }
type Saved = { owner: string; workspace: string; build: string }

/** Set at build time (vite `define`). */
declare const __BUILD_ID__: string
export const BUILD_ID = __BUILD_ID__

/** A cache is reused only by the same sign-in and the same web build: a newer bundle may reduce events differently. */
export function usableCache<T extends Saved>(cached: T | undefined, owner: string, build: string): T | null {
  return cached && cached.owner === owner && cached.build === build ? cached : null
}

function open(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, 1)
    req.onupgradeneeded = () => req.result.createObjectStore(STORE)
    req.onsuccess = () => resolve(req.result)
    req.onerror = () => reject(req.error)
  })
}

async function run<T>(mode: IDBTransactionMode, fn: (s: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const db = await open()
  try {
    return await new Promise<T>((resolve, reject) => {
      const req = fn(db.transaction(STORE, mode).objectStore(STORE))
      req.onsuccess = () => resolve(req.result)
      req.onerror = () => reject(req.error)
    })
  } finally {
    db.close()
  }
}

const available = () => typeof indexedDB !== 'undefined'

async function load<T extends Saved>(key: string, owner: string): Promise<T | null> {
  if (!available()) return null
  try {
    return usableCache(await run<T | undefined>('readonly', (s) => s.get(key)), owner, BUILD_ID)
  } catch {
    return null
  }
}

async function save(key: string, saved: Saved): Promise<void> {
  if (!available()) return
  try {
    await run('readwrite', (s) => s.put(saved, key))
  } catch {
    // A full or blocked disk only costs the warm start.
  }
}

export const loadCache = async (owner: string, workspace: string): Promise<Replica | null> => (await load<Cached>(keyOf(workspace), owner))?.replica ?? null
export const saveCache = (cached: Cached) => save(keyOf(cached.workspace), cached)

export const loadPulse = async (owner: string, workspace: string): Promise<PulseAnswer | null> => (await load<CachedPulse>(pulseKeyOf(workspace), owner))?.answer ?? null
export const savePulse = (cached: CachedPulse) => save(pulseKeyOf(cached.workspace), cached)

export async function loadPictures(workspace: string): Promise<Pictures | undefined> {
  if (!available()) return undefined
  return run<Pictures | undefined>('readonly', (s) => s.get(picturesKeyOf(workspace))).catch(() => undefined)
}

let wiped = 0
/** How many times everything was forgotten. */
export const wipes = () => wiped

/** `since` is `wipes()` from before the pictures were drawn: after a sign-out they are not written back. */
export async function savePictures(workspace: string, pictures: Pictures, since: number): Promise<void> {
  if (!available() || since !== wiped) return
  try {
    await run('readwrite', (s) => s.put(pictures, picturesKeyOf(workspace)))
  } catch {
    // A full or blocked disk only costs the pictures.
  }
}

export async function loadMe(): Promise<Me | null> {
  if (!available()) return null
  try {
    const me = await run<Me | undefined>('readonly', (s) => s.get(ME_KEY))
    return me && typeof me.id === 'string' && typeof me.name === 'string' && Array.isArray(me.workspaces) ? me : null
  } catch {
    return null
  }
}

/** `since` is `wipes()` from when `me` was told: after a sign-out it is not written back. */
export async function saveMe(me: Me, since: number): Promise<void> {
  if (!available() || since !== wiped) return
  try {
    await run('readwrite', (s) => s.put(me, ME_KEY))
  } catch {
    // A full or blocked disk only costs opening without the server.
  }
}

/** Forgets one workspace's replica, or everything kept. */
export async function clearCache(workspace?: string): Promise<void> {
  if (!workspace) wiped++
  if (!available()) return
  try {
    await run('readwrite', (s) => (workspace ? s.delete(keyOf(workspace)) : s.clear()))
  } catch {
    // Nothing to clear.
  }
}
