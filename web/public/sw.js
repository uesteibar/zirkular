// Caches the app shell so the app opens offline and fast. It never touches /api:
// the data comes from the replica in the page, and a stale answer there would be a bug.
// It also shows the pushes the server sends (law 28): one notification per issue of a workspace.
// A new name when a file of SHELL changes (v4: the reminder's clock, v5: a kept page that was not the app): activate then drops the old copies.
const CACHE = 'zirkular-shell-v5'
const SHELL = ['/', '/manifest.webmanifest', '/icons/icon.svg', '/icons/icon-192.png', '/icons/apple-touch-icon.png', '/icons/clock-mark.png']
const API_PREFIX = '/api/'
const ASSETS_PREFIX = '/assets/'

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE).then((c) => c.addAll(SHELL)).then(() => self.skipWaiting()))
})

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((names) => Promise.all(names.filter((n) => n !== CACHE).map((n) => caches.delete(n))))
      .then(() => self.clients.claim()),
  )
})

self.addEventListener('fetch', (event) => {
  const req = event.request
  const url = new URL(req.url)
  if (req.method !== 'GET' || url.origin !== self.location.origin || url.pathname.startsWith(API_PREFIX)) return

  if (req.mode === 'navigate') {
    // The page itself: always try the network so a new build shows up, fall back to the cached shell, also when
    // what answers is the error page of a server that failed or of a proxy without it.
    const cachedShell = () => caches.match('/')
    event.respondWith(
      fetch(req)
        .then((res) => {
          if (res.status >= 500) return cachedShell().then((r) => r ?? res)
          // Only the app's own page becomes the shell, not a page for agents that someone opened.
          if (res.ok && res.headers.get('content-type')?.startsWith('text/html')) {
            const copy = res.clone()
            void caches.open(CACHE).then((c) => c.put('/', copy))
          }
          return res
        })
        .catch(() => cachedShell().then((r) => r ?? Response.error())),
    )
    return
  }

  // Built files have the hash of their content in the name, so a cached copy is never stale.
  const cacheFirst = url.pathname.startsWith(ASSETS_PREFIX) || SHELL.includes(url.pathname)
  if (!cacheFirst) return
  event.respondWith(
    caches.match(req).then(
      (hit) =>
        hit ??
        fetch(req).then((res) => {
          if (res.ok) {
            const copy = res.clone()
            void caches.open(CACHE).then((c) => c.put(req, copy))
          }
          return res
        }),
    ),
  )
})

// Pushes. The browser has already decrypted the body: it is the payload of the push wire contract (ZIR-90 section 4).
const PUSH_VERSION = 1
const PUSH_SHOW = 'show'
const PUSH_CLEAR = 'clear'
const ICON = '/icons/icon-192.png'
// A reminder: an issue's due time came. Its picture is a clock where the face of who wrote goes.
const DUE_KIND = 'due'
const CLOCK_ICON = '/icons/clock-mark.png'
// How late a reminder may be and still say "now".
const DUE_NOW_MS = 5 * 60 * 1000
// Where a notification opens, after its workspace: the routes of web/src/shell/routes.ts (`path.issue`, `path.decisions`).
const ISSUE_PATH = '/issue/'
const DECISIONS_PATH = '/decisions/'

/** Issue keys repeat between workspaces. A server from before them names none, and `/issue/KEY` still leads somewhere. */
const inWorkspace = (p) => (p.workspace ? '/' + encodeURIComponent(p.workspace) : '')
const tagOf = (p) => (p.workspace ? p.workspace + '/' + p.issue : p.issue)

// The pictures of who wrote. The page draws them and keeps them beside its replica
// (web/src/push/pictures.ts); this worker only looks them up.
const DB_NAME = 'zirkular'
const STORE = 'kv'
const PICTURES_PREFIX = 'pictures:'
const PICTURE_TYPE = 'data:image/png;base64,'
const PICTURE_WAIT_MS = 1000

/** Every workspace's record. Never creates the database: the page could then not open its own. */
function pictureRecords() {
  return new Promise((resolve, reject) => {
    const opening = indexedDB.open(DB_NAME)
    opening.onupgradeneeded = () => opening.transaction.abort()
    opening.onerror = () => reject(opening.error)
    opening.onsuccess = () => {
      const db = opening.result
      try {
        const keys = IDBKeyRange.bound(PICTURES_PREFIX, PICTURES_PREFIX + '\uffff')
        const read = db.transaction(STORE, 'readonly').objectStore(STORE).getAll(keys)
        read.onsuccess = () => resolve(read.result)
        read.onerror = () => reject(read.error)
      } catch (e) {
        reject(e)
      } finally {
        db.close()
      }
    }
  })
}

/** The picture of `actorId`, the one drawn last of any workspace; else the Zirkular icon, soon in any case. */
function pictureOf(actorId) {
  if (!actorId) return Promise.resolve(ICON)
  let timer
  const late = new Promise((resolve) => (timer = setTimeout(() => resolve([]), PICTURE_WAIT_MS)))
  return Promise.race([pictureRecords(), late])
    .then((records) => {
      const found = records.map((r) => r && r.members && r.members[actorId]).filter((m) => m && String(m.url).startsWith(PICTURE_TYPE))
      return found.sort((a, b) => b.at - a.at)[0]?.url ?? ICON
    })
    .catch(() => ICON)
    .finally(() => clearTimeout(timer))
}

/** One push at a time for a tag: a `clear` must not overtake the `show` that is still looking for its picture. */
const turns = new Map()
function inTurn(tag, work) {
  const done = (turns.get(tag) || Promise.resolve()).then(work)
  const settled = done.catch(() => {})
  turns.set(tag, settled)
  settled.then(() => turns.get(tag) === settled && turns.delete(tag))
  return done
}

const isReminder = (newest) => newest.kind === DUE_KIND && !!newest.due_at
const two = (n) => String(n).padStart(2, '0')

/** When it was due, by this device's clock and zone, with the date as the due chips write it (web/src/ui/dueDate.ts).
    android/parity/reminder-words.json holds this and the phone to the same words. */
function dueWords(at, now) {
  const due = new Date(at)
  const time = two(due.getHours()) + ':' + two(due.getMinutes())
  if (now - at <= DUE_NOW_MS) return 'Due now \u00b7 ' + time
  const today = new Date(now)
  if (due.toDateString() === today.toDateString()) return 'Was due at ' + time
  const year = due.getFullYear() === today.getFullYear() ? '' : ', ' + due.getFullYear()
  return 'Was due ' + due.toLocaleDateString('en-US', { month: 'short', day: 'numeric' }) + year + ', ' + time
}

/** The notification a `show` makes, or null for anything this worker does not know. */
function notificationOf(p) {
  if (!p || p.v !== PUSH_VERSION || p.type !== PUSH_SHOW || !p.issue) return null
  const newest = p.newest || {}
  const more = p.count > 1 ? ' \u00b7 ' + p.count + ' new' : ''
  // A reminder is nobody's words: the title goes without the key, which follows when it was due.
  const reminder = isReminder(newest)
  const said = reminder
    ? dueWords(newest.due_at, Date.now()) + ' \u00b7 ' + p.issue
    : (newest.actor ? newest.actor + ': ' : '') + (newest.text || '')
  return {
    title: reminder ? p.title || '' : p.issue + ' ' + (p.title || ''),
    options: {
      tag: tagOf(p),
      body: said + more,
      icon: reminder ? CLOCK_ICON : ICON,
      // A silent update changes the text without a sound; an alert sounds again even though the tag is the same.
      silent: !p.alert,
      renotify: !!p.alert,
      data: { open: p.open || { issue: p.issue }, workspace: p.workspace },
    },
  }
}

function readPush(event) {
  try {
    return event.data ? event.data.json() : null
  } catch {
    return null
  }
}

self.addEventListener('push', (event) => {
  const p = readPush(event)
  if (!p || p.v !== PUSH_VERSION) return
  if (p.type === PUSH_CLEAR && p.issue) {
    const close = () => self.registration.getNotifications({ tag: tagOf(p) }).then((list) => list.forEach((n) => n.close()))
    event.waitUntil(inTurn(tagOf(p), close))
    return
  }
  const n = notificationOf(p)
  if (!n) return
  const show = async () => {
    if (!isReminder(p.newest || {})) n.options.icon = await pictureOf((p.newest || {}).actor_id)
    await self.registration.showNotification(n.title, n.options)
  }
  event.waitUntil(inTurn(n.options.tag, show))
})

function targetOf(data) {
  const open = (data && data.open) || {}
  if (open.request) return inWorkspace(data) + DECISIONS_PATH + encodeURIComponent(open.request)
  if (open.issue) return inWorkspace(data) + ISSUE_PATH + encodeURIComponent(open.issue)
  return '/'
}

self.addEventListener('notificationclick', (event) => {
  event.notification.close()
  const target = targetOf(event.notification.data)
  event.waitUntil(
    self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((tabs) => {
      const tab = tabs.find((t) => new URL(t.url).origin === self.location.origin)
      const openNew = () => self.clients.openWindow(target)
      if (!tab) return openNew()
      // A tab the worker does not control cannot be navigated: open one instead.
      return tab
        .focus()
        .then((focused) => (focused || tab).navigate(self.location.origin + target))
        .catch(openNew)
    }),
  )
})
