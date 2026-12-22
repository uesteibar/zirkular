// Caches the app shell so the app opens offline and fast. It never touches /api:
// the data comes from the replica in the page, and a stale answer there would be a bug.
// It also shows the pushes the server sends (law 28): one notification per issue of a workspace.
const CACHE = 'zirkular-shell-v2'
const SHELL = ['/', '/manifest.webmanifest', '/icons/icon.svg', '/icons/icon-192.png', '/icons/apple-touch-icon.png']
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
    // The page itself: always try the network so a new build shows up, fall back to the cached shell.
    event.respondWith(
      fetch(req)
        .then((res) => {
          if (res.ok) {
            const copy = res.clone()
            void caches.open(CACHE).then((c) => c.put('/', copy))
          }
          return res
        })
        .catch(() => caches.match('/').then((r) => r ?? Response.error())),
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
// Where a notification opens, after its workspace: the routes of web/src/shell/routes.ts (`path.issue`, `path.decisions`).
const ISSUE_PATH = '/issue/'
const DECISIONS_PATH = '/decisions/'

/** Issue keys repeat between workspaces. A server from before them names none, and `/issue/KEY` still leads somewhere. */
const inWorkspace = (p) => (p.workspace ? '/' + encodeURIComponent(p.workspace) : '')
const tagOf = (p) => (p.workspace ? p.workspace + '/' + p.issue : p.issue)

/** The notification a `show` makes, or null for anything this worker does not know. */
function notificationOf(p) {
  if (!p || p.v !== PUSH_VERSION || p.type !== PUSH_SHOW || !p.issue) return null
  const newest = p.newest || {}
  const more = p.count > 1 ? ' \u00b7 ' + p.count + ' new' : ''
  return {
    title: p.issue + ' ' + (p.title || ''),
    options: {
      tag: tagOf(p),
      body: (newest.actor ? newest.actor + ': ' : '') + (newest.text || '') + more,
      icon: ICON,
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
    event.waitUntil(self.registration.getNotifications({ tag: tagOf(p) }).then((list) => list.forEach((n) => n.close())))
    return
  }
  const n = notificationOf(p)
  if (n) event.waitUntil(self.registration.showNotification(n.title, n.options))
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
