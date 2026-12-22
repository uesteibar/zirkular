import type { Replica } from './types'

const DB_NAME = 'zirkular'
const STORE = 'kv'
/** One replica is kept for each workspace, by its id: a slug can change, and go to another workspace. */
const keyOf = (workspace: string) => `replica:${workspace}`

/** The replica as last saved, and whose it is: a different sign-in or a fresh database must not reuse it. */
export type Cached = { owner: string; workspace: string; build: string; replica: Replica }

/** Set at build time (vite `define`). */
declare const __BUILD_ID__: string
export const BUILD_ID = __BUILD_ID__

/** A cache is reused only by the same sign-in and the same web build: a newer bundle may reduce events differently. */
export function usableCache(cached: Cached | undefined, owner: string, build: string): Replica | null {
  return cached && cached.owner === owner && cached.build === build ? cached.replica : null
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

export async function loadCache(owner: string, workspace: string): Promise<Replica | null> {
  if (!available()) return null
  try {
    const cached = await run<Cached | undefined>('readonly', (s) => s.get(keyOf(workspace)))
    return usableCache(cached, owner, BUILD_ID)
  } catch {
    return null
  }
}

export async function saveCache(cached: Cached): Promise<void> {
  if (!available()) return
  try {
    await run('readwrite', (s) => s.put(cached, keyOf(cached.workspace)))
  } catch {
    // A full or blocked disk only costs the warm start.
  }
}

/** Forgets one workspace, or all of them. */
export async function clearCache(workspace?: string): Promise<void> {
  if (!available()) return
  try {
    await run('readwrite', (s) => (workspace ? s.delete(keyOf(workspace)) : s.clear()))
  } catch {
    // Nothing to clear.
  }
}
