/** IndexedDB in memory, as much of it as replica/idb.ts uses. Requests answer in the order they are made. */
export function memoryIndexedDB() {
  const kv = new Map<string, unknown>()
  const request = <T>(answer: () => T) => {
    const req = { result: undefined as T | undefined, onsuccess: null as (() => void) | null, onerror: null, onupgradeneeded: null }
    queueMicrotask(() => {
      req.result = answer()
      req.onsuccess?.()
    })
    return req
  }
  const store = {
    get: (key: string) => request(() => kv.get(key)),
    put: (value: unknown, key: string) => request(() => void kv.set(key, structuredClone(value))),
    delete: (key: string) => request(() => void kv.delete(key)),
    clear: () => request(() => kv.clear()),
  }
  const db = { transaction: () => ({ objectStore: () => store }), close: () => {} }
  return { kv, indexedDB: { open: () => request(() => db) } }
}
