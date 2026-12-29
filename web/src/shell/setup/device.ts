import { create } from 'zustand'
import { useSession } from '../../session'
import { remember, stored } from '../../ui/state'
import { useWorkspace, workspaceNow } from '../workspaces'
import type { Way } from './rules'

/** All that this device keeps of the first steps, per person and workspace. The rest is on the board. */
export type Kept = {
  way?: Way
  /** The code of the line to paste, and when it runs out. */
  code?: string
  until?: number
  copiedAt?: number
  /** The panel is folded into the card. */
  folded?: boolean
  /** A phone's page is closed. Not said, it goes by `folded`. */
  shut?: boolean
  /** They closed the steps after the last one. */
  over?: boolean
}

const PREFIX = 'zk-set-up:'
const useDevice = create<{ kept: Record<string, Kept | null> }>(() => ({ kept: {} }))

const keyIn = (workspace: string | undefined, me: string | undefined) => (workspace && me ? `${PREFIX}${workspace}:${me}` : null)
export const keptKey = () => keyIn(workspaceNow()?.id, useSession.getState().member?.id)

function parse(raw: string): Kept | null {
  try {
    const kept: unknown = JSON.parse(raw)
    return kept && typeof kept === 'object' ? (kept as Kept) : null
  } catch {
    return null
  }
}

/** Read from the device once, so that the same record is the same object. */
const loaded = new Map<string, Kept | null>()
function load(key: string) {
  if (!loaded.has(key)) loaded.set(key, parse(stored(key, '')))
  return loaded.get(key)!
}

export const keptAt = (key: string | null): Kept | null => (key ? (useDevice.getState().kept[key] ?? load(key)) : null)

export function useKept(): Kept | null {
  const key = keyIn(useWorkspace()?.id, useSession((s) => s.member?.id))
  const written = useDevice((s) => (key ? s.kept[key] : null))
  return written ?? (key ? load(key) : null)
}

function put(key: string, kept: Kept) {
  remember(key, JSON.stringify(kept))
  useDevice.setState((s) => ({ kept: { ...s.kept, [key]: kept } }))
}

/** Changes part of the record. `key` is for a write that comes later, when another workspace may be on screen. */
export function keep(part: Kept, key = keptKey()) {
  if (key) put(key, { ...keptAt(key), ...part })
}

export function endSteps() {
  const key = keptKey()
  if (key) put(key, { over: true })
}

/** On sign-out: whoever uses this device next must not find a code that lets an agent in. */
export function forgetCodes() {
  try {
    for (const key of Object.keys(localStorage).filter((k) => k.startsWith(PREFIX))) {
      const kept = keptAt(key)
      if (kept?.code) put(key, { ...kept, code: undefined, until: undefined, copiedAt: undefined })
    }
  } catch {
    // Private mode: nothing was kept.
  }
}
