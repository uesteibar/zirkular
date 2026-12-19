import { useState } from 'react'
import { Link } from 'react-router'
import { useReplica } from '../replica/store'
import type { Member, Project } from '../replica/types'
import { path } from '../shell/routes'
import { ProjectIcon } from './ProjectIcon'
import { FALLBACK_GLYPH, GLYPHS } from './icons'

export const useMember = (id: string | null | undefined): Member | undefined =>
  useReplica((s) => (id ? s.view.members[id] : undefined))

export const useProject = (id: string | null | undefined): Project | undefined =>
  useReplica((s) => (id ? s.view.projects[id] : undefined))

export const memberPath = (id: string) => `/member/${id}`

const describe = (m: Member) => m.name + (m.kind === 'agent' ? ' · agent' : '')

type AvProps = { member?: Member; size?: 's16' | 's28' | 's40' | 's72' }

const cls = (...c: (string | undefined)[]) => ['av', ...c].filter(Boolean).join(' ')

/** The picture a member shows, or null for its glyph or initials: it has none, or this one already failed to load. */
export const imageToShow = (member: Member, failed: string | null): string | null =>
  member.avatar_image && member.avatar_image !== failed ? member.avatar_image : null

/** What a tile shows: the member's picture, until that very picture fails to load. */
function useImage(member: Member) {
  // Remembering which value failed, not that one did, gives a changed image its own try.
  const [failed, setFailed] = useState<string | null>(null)
  const image = imageToShow(member, failed)
  return { image, onError: () => setFailed(image) }
}

/** The agent tile: its own picture, and its glyph when there is none or it will not load. */
function AgentAv({ member, size }: { member: Member; size?: AvProps['size'] }) {
  const { image, onError } = useImage(member)
  if (image) {
    return (
      <span className={cls('agent', size, 'has-img')}>
        <img src={image} alt="" onError={onError} />
      </span>
    )
  }
  const glyph = GLYPHS[member.avatar] ?? GLYPHS[FALLBACK_GLYPH]!
  return (
    <span className={cls('agent', size)}>
      <svg viewBox="0 0 20 20" aria-hidden="true" dangerouslySetInnerHTML={{ __html: glyph }} />
    </span>
  )
}

/** The person tile: their picture, and their initials when there is none or it will not load. */
function PersonAv({ member, size }: { member: Member; size?: AvProps['size'] }) {
  const { image, onError } = useImage(member)
  if (image) {
    return (
      <span className={cls(size, 'has-img')}>
        <img src={image} alt="" onError={onError} />
      </span>
    )
  }
  return <span className={cls(size)}>{member.avatar}</span>
}

/** Initials or a picture for a person, a glyph or a picture for an agent, a dashed ring for nobody. */
export function Av({ member, size }: AvProps) {
  if (!member) return <span className={cls('none', size)} />
  if (member.kind === 'agent') return <AgentAv member={member} size={size} />
  return <PersonAv member={member} size={size} />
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

/** An inline mention: a person's avatar and short name, or a project's icon and name, linking to it. */
/** `tight` drops the right padding, for a mention that a `’s` follows. */
export function Mention({ id, tight }: { id: string | null | undefined; tight?: boolean }) {
  const m = useMember(id)
  const project = useProject(id)
  if (!id) return <span className="muted">nobody</span>
  if (m) {
    return (
      <Link className={tight ? 'mention tight' : 'mention'} to={memberPath(id)} title={describe(m)}>
        <Av member={m} size="s16" />
        <span>{m.short}</span>
      </Link>
    )
  }
  if (project) {
    return (
      <Link className={tight ? 'mention tight' : 'mention'} to={path.project(project.id)} title={project.name}>
        <ProjectIcon id={project.id} size="sm" />
        <span>{project.name}</span>
      </Link>
    )
  }
  return <>@{id}</>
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
