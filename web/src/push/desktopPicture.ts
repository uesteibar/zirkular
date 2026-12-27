/** The picture that goes with a `show` to the desktop app, drawn as it is shown. */
import { useSession } from '../session'
import { loadCache } from '../replica/idb'
import { useReplica } from '../replica/store'
import type { Member } from '../replica/types'
import { useWorkspaces } from '../shell/workspaces'
import { drawMember } from './picture'
import { CLOCK, CLOCK_MARKED, DUE_KIND } from './reminder'

export const PICTURE_WAIT_MS = 1_000

type Shown = { workspace: string; newest?: { kind?: string; actor_id?: string } }

/** Member ids are the same in every workspace: the open one, else what is kept of the message's. */
async function memberOf(slug: string, id: string): Promise<Member | undefined> {
  const open = useReplica.getState().base.members[id]
  if (open) return open
  const me = useSession.getState().member?.id
  const workspace = useWorkspaces.getState().list.find((w) => w.slug === slug)?.id
  if (!me || !workspace) return undefined
  return (await loadCache(me, workspace))?.members[id]
}

/** macOS puts the app's icon beside the picture itself; elsewhere the picture carries it. */
const marked = () => !/Mac/.test(navigator.userAgent)

/** A PNG the server serves, as the app takes a picture. */
async function served(path: string): Promise<string | undefined> {
  const res = await fetch(path)
  if (!res.ok) return undefined
  const bytes = new Uint8Array(await res.arrayBuffer())
  return `data:image/png;base64,${btoa(bytes.reduce((text, byte) => text + String.fromCharCode(byte), ''))}`
}

async function draw({ workspace, newest }: Shown): Promise<string | undefined> {
  if (newest?.kind === DUE_KIND) return served(marked() ? CLOCK_MARKED : CLOCK)
  if (!newest?.actor_id) return undefined
  const member = await memberOf(workspace, newest.actor_id)
  return member && drawMember(member, marked())
}

/** Undefined rather than late: a notification never waits long for its picture, or fails for it. */
export function pictureFor(shown: Shown): Promise<string | undefined> {
  let timer: ReturnType<typeof setTimeout> | undefined
  const late = new Promise<undefined>((resolve) => (timer = setTimeout(() => resolve(undefined), PICTURE_WAIT_MS)))
  return Promise.race([draw(shown), late])
    .catch(() => undefined)
    .finally(() => clearTimeout(timer))
}
