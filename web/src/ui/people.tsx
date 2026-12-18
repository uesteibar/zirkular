import { Link } from 'react-router'
import { useReplica } from '../replica/store'
import type { Member } from '../replica/types'
import { FALLBACK_GLYPH, GLYPHS } from './icons'

export const useMember = (id: string | null | undefined): Member | undefined =>
  useReplica((s) => (id ? s.view.members[id] : undefined))

export const memberPath = (id: string) => `/member/${id}`

const describe = (m: Member) => m.name + (m.kind === 'agent' ? ' · agent' : '')

type AvProps = { member?: Member; size?: 's16' | 's28' | 's40' | 's72' }

/** Initials for a person, a glyph for an agent, a dashed ring for nobody. */
export function Av({ member, size }: AvProps) {
  const cls = (...c: (string | undefined)[]) => ['av', ...c].filter(Boolean).join(' ')
  if (!member) return <span className={cls('none', size)} />
  if (member.kind === 'agent') {
    const glyph = GLYPHS[member.avatar] ?? GLYPHS[FALLBACK_GLYPH]!
    return (
      <span className={cls('agent', size)}>
        <svg viewBox="0 0 20 20" aria-hidden="true" dangerouslySetInnerHTML={{ __html: glyph }} />
      </span>
    )
  }
  return <span className={cls(size)}>{member.avatar}</span>
}

export function AvById({ id, size }: { id: string | null | undefined; size?: AvProps['size'] }) {
  return <Av member={useMember(id)} size={size} />
}

/** The gutter avatar; links to the profile. */
export function AvLink({ id, size }: { id: string; size?: AvProps['size'] }) {
  const m = useMember(id)
  if (!m) return <Av size={size} />
  return (
    <Link className="av-link" to={memberPath(id)} title={describe(m)}>
      <Av member={m} size={size} />
    </Link>
  )
}

/** An inline mention: avatar and name, linking to the profile. */
/** `tight` drops the right padding, for a mention that a `’s` follows. */
export function Mention({ id, tight }: { id: string | null | undefined; tight?: boolean }) {
  const m = useMember(id)
  if (!id) return <span className="muted">nobody</span>
  if (!m) return <>@{id}</>
  return (
    <Link className={tight ? 'mention tight' : 'mention'} to={memberPath(id)} title={describe(m)}>
      <Av member={m} size="s16" />
      <span>{m.short}</span>
    </Link>
  )
}

/** A subject's name next to a gutter avatar. */
export function NameLink({ id }: { id: string }) {
  const m = useMember(id)
  if (!m) return <span className="name-link">someone</span>
  return (
    <Link className="name-link" to={memberPath(id)}>
      {m.short}
    </Link>
  )
}
