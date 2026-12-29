import { useEffect, useLayoutEffect, useRef, type RefObject } from 'react'
import { useNavigate } from 'react-router'
import { useReplica } from '../../replica/store'
import { useSession } from '../../session'
import { segmentPath, type Segment } from '../../shell/inboxNav'
import { useUi } from '../../ui/state'
import { pendingRequestCount } from '../requestGroups'
import { unreadCount } from './rows'
import { useInbox } from './store'

/** The requests waiting for me and my unread mentions: totals, whatever the project filter shows. */
export function useInboxTotals() {
  const me = useSession((s) => s.member!.id)
  const decisions = useReplica((s) => pendingRequestCount(Object.values(s.view.requests), me))
  const mentions = useInbox((s) => unreadCount(s.rows))
  return { decisions, mentions }
}

const SEGMENTS: [Segment, string][] = [
  ['decisions', 'Decisions'],
  ['mentions', 'Mentions'],
]

/** Set when the keyboard switched segments: the other page's toggle takes the focus back. */
let refocus = false

/** Decisions | Mentions, on top of the list of each. Showing it makes its segment the one the Inbox opens on. */
export function SegmentBar({ segment }: { segment: Segment }) {
  const navigate = useNavigate()
  const totals = useInboxTotals()
  const current = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    useUi.getState().setInboxSegment(segment)
    if (refocus) current.current?.focus()
    refocus = false
  }, [segment])

  return (
    <div className="ib-seg">
      <div className="seg" role="group" aria-label="Inbox">
        {SEGMENTS.map(([id, label]) => (
          <button
            key={id}
            ref={id === segment ? current : undefined}
            type="button"
            className={id === segment ? 'on' : ''}
            aria-pressed={id === segment}
            onClick={(e) => {
              if (id === segment) return
              // A click made with the keyboard has no pointer presses.
              refocus = e.detail === 0
              void navigate(segmentPath(id))
            }}
          >
            {label}
            {totals[id] > 0 && <span className="num">{totals[id]}</span>}
          </button>
        ))}
      </div>
    </div>
  )
}

const scrolled = new Map<string, number>()

/** A list comes back scrolled as it was left, for this visit. `key` is the list's own path, `hidden` whether an item covers it. */
export function useKeptScroll(key: string, list: RefObject<HTMLDivElement | null>, hidden = false) {
  useLayoutEffect(() => {
    const el = list.current
    if (!el) return
    el.scrollTop = scrolled.get(key) ?? 0
    const keep = () => void scrolled.set(key, el.scrollTop)
    el.addEventListener('scroll', keep, { passive: true })
    return () => el.removeEventListener('scroll', keep)
  }, [key, list, hidden])
}
