import type { Status } from '../replica/types'
import { ICONS } from './icon-paths'

type IconProps = { name: string; size?: 'sm'; className?: string }

/** A Lucide icon. The markup is the prototype's own, static strings. */
export function Icon({ name, size, className }: IconProps) {
  return (
    <svg
      className={['i', size, className].filter(Boolean).join(' ')}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.75"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      dangerouslySetInnerHTML={{ __html: ICONS[name] ?? '' }}
    />
  )
}

export function Chevron({ open, small }: { open: boolean; small?: boolean }) {
  return <Icon name="chevron-right" size={small ? 'sm' : undefined} className={'chev' + (open ? ' open' : '')} />
}

export function Mark() {
  return (
    <svg viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <circle cx="8" cy="8" r="5" stroke="currentColor" strokeWidth="1.6" />
      <circle cx="12.6" cy="3.6" r="1.7" fill="currentColor" />
    </svg>
  )
}

export const FALLBACK_GLYPH = 'star'

/** Agent avatars, on a 20 by 20 box. */
export const GLYPHS: Record<string, string> = {
  orbit:
    '<circle cx="10" cy="10" r="5.2" fill="none" stroke="currentColor" stroke-width="1.9"/><circle cx="15.4" cy="4.8" r="2.1" fill="currentColor"/>',
  stack:
    '<rect x="3.5" y="4" width="13" height="2.8" rx="1.4" fill="currentColor"/><rect x="3.5" y="8.6" width="9.5" height="2.8" rx="1.4" fill="currentColor"/><rect x="3.5" y="13.2" width="6" height="2.8" rx="1.4" fill="currentColor"/>',
  grid: '<circle cx="5" cy="5" r="1.7" fill="currentColor"/><circle cx="10" cy="5" r="1.7" fill="currentColor"/><circle cx="15" cy="5" r="1.7" fill="currentColor"/><circle cx="5" cy="10" r="1.7" fill="currentColor"/><circle cx="10" cy="10" r="1.7" fill="currentColor"/><circle cx="5" cy="15" r="1.7" fill="currentColor"/>',
  star: '<path d="M10 2.8l1.7 5.5 5.5 1.7-5.5 1.7L10 17.2l-1.7-5.5L2.8 10l5.5-1.7z" fill="currentColor"/>',
}

const STATUS_SVG: Record<Status, string> = {
  backlog:
    '<circle cx="7" cy="7" r="5.6" fill="none" stroke="#9b9ba4" stroke-width="1.5" stroke-dasharray="1.5 2.05"/>',
  todo: '<circle cx="7" cy="7" r="5.6" fill="none" stroke="#8b8b94" stroke-width="1.5"/>',
  in_progress:
    '<circle cx="7" cy="7" r="5.6" fill="none" stroke="#52525b" stroke-width="1.5"/><path d="M7 3.4A3.6 3.6 0 0 1 7 10.6Z" fill="#52525b"/>',
  waiting:
    '<circle cx="7" cy="7" r="5.6" fill="none" stroke="#52525b" stroke-width="1.5"/><path d="M7 4v3.2l2 1.2" fill="none" stroke="#52525b" stroke-width="1.4" stroke-linecap="round" stroke-linejoin="round"/>',
  in_review:
    '<circle cx="7" cy="7" r="5.6" fill="none" stroke="#3f3f46" stroke-width="1.5"/><path d="M7 3.4A3.6 3.6 0 1 1 3.4 7H7Z" fill="#3f3f46"/>',
  done: '<circle cx="7" cy="7" r="6.3" fill="#27272a"/><path d="M4.4 7.2l1.8 1.8 3.5-3.7" fill="none" stroke="#fff" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"/>',
  canceled:
    '<circle cx="7" cy="7" r="6.3" fill="#a1a1aa"/><path d="M5 5l4 4M9 5l-4 4" stroke="#fff" stroke-width="1.5" stroke-linecap="round"/>',
}

export function StatusIcon({ status }: { status: Status }) {
  return <svg className="st" viewBox="0 0 14 14" aria-hidden="true" dangerouslySetInnerHTML={{ __html: STATUS_SVG[status] }} />
}
