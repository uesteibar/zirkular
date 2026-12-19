/**
 * A tiny picture and a tiny demo for case 6, uploaded once to the dev server the mock runs against
 * and remembered by id. Without a server they stay empty and the request shows broken media.
 */
const KEY = 'zk-mock:zir-59:media'

export type MockMedia = { image: string; demo: string }

async function picture(): Promise<Blob> {
  const c = document.createElement('canvas')
  c.width = 640
  c.height = 360
  const g = c.getContext('2d')!
  g.fillStyle = '#fafafb'
  g.fillRect(0, 0, 640, 360)
  g.fillStyle = '#27272a'
  g.fillRect(0, 0, 640, 44)
  g.fillStyle = '#ececef'
  for (const [x, w] of [[24, 140], [24, 220], [24, 180]] as const) g.fillRect(x, 80 + (x === 24 && w === 220 ? 36 : w === 180 ? 72 : 0), w, 16)
  g.fillStyle = '#dfdfe3'
  g.fillRect(280, 80, 336, 240)
  return new Promise((ok) => c.toBlob((b) => ok(b!), 'image/png'))
}

const DEMO = '<!doctype html><meta name=viewport content="width=device-width"><body style="margin:0;font:15px system-ui;display:grid;place-items:center;height:100vh;background:#fafafb;color:#27272a"><button style="font:inherit;padding:10px 18px;border:1px solid #27272a;border-radius:8px;background:#27272a;color:#fff" onclick="this.textContent=\'Saved\'">Save changes</button>'

async function upload(init: RequestInit, name: string): Promise<string> {
  const res = await fetch(`/api/attachments?name=${name}`, { method: 'POST', credentials: 'same-origin', ...init })
  if (!res.ok) throw new Error(`upload ${res.status}`)
  return ((await res.json()) as { attachment: { id: string } }).attachment.id
}

let pending: Promise<MockMedia | null> | null = null

export function mockMedia(): Promise<MockMedia | null> {
  const kept = localStorage.getItem(KEY)
  if (kept) return Promise.resolve(JSON.parse(kept) as MockMedia)
  pending ??= (async () => {
    try {
      const image = await upload({ body: await picture(), headers: { 'content-type': 'image/png' } }, 'zir-59-shot.png')
      const demo = await upload({ body: JSON.stringify({ html: DEMO, name: 'zir-59-demo.html' }), headers: { 'content-type': 'application/json' } }, 'zir-59-demo.html')
      const m = { image, demo }
      localStorage.setItem(KEY, JSON.stringify(m))
      return m
    } catch {
      return null
    }
  })()
  return pending
}
