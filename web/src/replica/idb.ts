import type { Replica } from './types'

const DB_NAME = 'zirkular'
const STORE = 'kv'
const KEY = 'replica'

/** The replica as last saved, and whose it is: a different sign-in or a fresh database must not reuse it. */
export type Cached = { owner: string; build: string; replica: Replica }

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

export async function loadCache(owner: string): Promise<Replica | null> {
  if (!available()) return null
  try {
    const cached = await run<Cached | undefined>('readonly', (s) => s.get(KEY))
    return usableCache(cached, owner, BUILD_ID)
  } catch {
    return null
  }
}

export async function saveCache(cached: Cached): Promise<void> {
  if (!available()) return
  try {
    await run('readwrite', (s) => s.put(cached, KEY))
  } catch {
    // A full or blocked disk only costs the warm start.
  }
}

export async function clearCache(): Promise<void> {
  if (!available()) return
  try {
    await run('readwrite', (s) => s.delete(KEY))
  } catch {
    // Nothing to clear.
  }
}
