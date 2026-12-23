/**
 * The pictures the service worker puts on a browser notification. It cannot draw,
 * so the page draws each member ahead of time and keeps the result beside the
 * replica: one record per workspace, which `web/public/sw.js` reads.
 */
import { BUILD_ID, loadPictures, savePictures, wipes } from '../replica/idb'
import { replicaWorkspace, useReplica } from '../replica/store'
import type { Member } from '../replica/types'
import { inDesktopApp } from './desktop'
import { drawMember } from './picture'

/** `of` is what the picture was drawn from; `at` tells the worker which of two workspaces drew last. */
export type Pictures = { build: string; members: Record<string, { of: string; url: string; at: number }> }

/** Long after a page opens, and after a change in members settles. */
const QUIET_MS = 2_000

const drawnFrom = (m: Member) => JSON.stringify([m.kind, m.avatar, m.avatar_image ?? null])

/** The record for `members`, drawing only who changed; null when `before` already is it. */
export async function picturesOf(
  members: Member[],
  before: Pictures | undefined,
  build: string,
  draw: (member: Member) => Promise<string>,
  now: number,
): Promise<Pictures | null> {
  const old = before?.build === build ? before.members : {}
  const next: Pictures['members'] = {}
  let changed = before?.build !== build
  for (const member of members) {
    const of = drawnFrom(member)
    if (old[member.id]?.of === of) {
      next[member.id] = old[member.id]!
      continue
    }
    try {
      next[member.id] = { of, url: await draw(member), at: now }
      changed = true
    } catch {
      // Left out: the worker shows the Zirkular icon, and the next pass tries again.
    }
  }
  changed ||= Object.keys(old).some((id) => !next[id])
  return changed ? { build, members: next } : null
}

const wanted = () => !inDesktopApp() && typeof Notification !== 'undefined' && Notification.permission === 'granted'

async function pass() {
  const { phase, base } = useReplica.getState()
  const workspace = replicaWorkspace()
  if (!wanted() || phase !== 'ready' || !workspace) return
  const since = wipes()
  const next = await picturesOf(Object.values(base.members), await loadPictures(workspace), BUILD_ID, (m) => drawMember(m, true), Date.now())
  // Nothing is written once a sign-out has cleared the storage.
  if (next) await savePictures(workspace, next, since)
}

let timer: ReturnType<typeof setTimeout> | undefined
let running: Promise<void> = Promise.resolve()

const whenIdle = (fn: () => void) => (typeof requestIdleCallback === 'function' ? requestIdleCallback(() => fn()) : fn())

/** Draws what is missing once the page has nothing better to do. */
export function drawPicturesSoon() {
  clearTimeout(timer)
  timer = setTimeout(() => whenIdle(() => void (running = running.then(pass).catch(() => {}))), QUIET_MS)
}

/** For the signed-in session: keeps the pictures of the open workspace's members up to date. Returns how to stop. */
export function keepPictures(): () => void {
  const stop = useReplica.subscribe((now, before) => {
    if (now.phase === 'ready' && (before.phase !== 'ready' || now.base.members !== before.base.members)) drawPicturesSoon()
  })
  drawPicturesSoon()
  return () => {
    stop()
    clearTimeout(timer)
  }
}
