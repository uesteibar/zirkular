import { useEffect } from 'react'
import { NavigationType, useLocation, useNavigate, useNavigationType } from 'react-router'
import { Icon } from '../ui/icons'

/** The furthest entry of this window's history, kept over a reload: the browser does not say how much is ahead. */
const LAST_KEY = 'zk.history.last'

/** The router numbers the entries of the history, from 0. A document that it has not seen has no number yet. */
const at = (): number | null => (window.history.state as { idx?: number } | null)?.idx ?? null

/** Before the router starts: what an earlier document kept says nothing about one that starts over. */
export function startHistory() {
  if (at() === null) sessionStorage.removeItem(LAST_KEY)
}

function useHistoryEnds() {
  useLocation()
  const type = useNavigationType()
  const now = at() ?? 0
  const last = type === NavigationType.Push ? now : Math.max(now, Number(sessionStorage.getItem(LAST_KEY)))
  useEffect(() => sessionStorage.setItem(LAST_KEY, String(last)), [last])
  return { back: now > 0, forward: now < last }
}

/** Back and Forward for a window that has no buttons of its own for them: the desktop app's. */
export function HistoryButtons() {
  const navigate = useNavigate()
  const { back, forward } = useHistoryEnds()
  return (
    <>
      <button className="b-btn" aria-label="Back" data-tip="Back" disabled={!back} onClick={() => void navigate(-1)}>
        <Icon name="arrow-left" />
      </button>
      <button className="b-btn" aria-label="Forward" data-tip="Forward" disabled={!forward} onClick={() => void navigate(1)}>
        <Icon name="arrow-right" />
      </button>
    </>
  )
}
