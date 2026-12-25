import { useEffect, useState } from 'react'
import { NavigationType, useLocation, useNavigationType } from 'react-router'
import { Icon } from '../ui/icons'
import { appLink, follow, inAndroidBrowser, isOffered, landing } from './openInApp'

/** Fields that bring the keyboard up. */
const TEXT_FIELD =
  'textarea, [contenteditable]:not([contenteditable="false"]), input:not([type="checkbox"], [type="radio"], [type="file"], [type="button"], [type="submit"], [type="range"])'

const isTextField = (target: EventTarget | null) => target instanceof Element && target.matches(TEXT_FIELD)

/**
 * Whether the reader is in a text field. A field that the page focused as it loaded, the sign-in's email, brings no
 * keyboard up until it is touched: it was focused before this listens.
 */
function useTyping() {
  const [typing, setTyping] = useState(false)
  useEffect(() => {
    const enter = (e: Event) => isTextField(e.target) && setTyping(true)
    const leave = () => setTyping(false)
    const events = [['focusin', enter], ['pointerdown', (e: Event) => e.target === document.activeElement && enter(e)], ['focusout', leave]] as const
    events.forEach(([type, on]) => document.addEventListener(type, on, true))
    return () => events.forEach(([type, on]) => document.removeEventListener(type, on, true))
  }, [])
  return typing
}

/** The floating "Open in app" pill of an Android browser, on the page the load landed on. */
export function OpenInApp() {
  const { pathname } = useLocation()
  const replaced = useNavigationType() === NavigationType.Replace
  const [visit, setVisit] = useState(() => landing(pathname))
  const next = follow(visit, pathname, replaced)
  if (next !== visit) setVisit(next)
  const [android] = useState(() => inAndroidBrowser(navigator.userAgent, (query) => window.matchMedia(query)))
  const typing = useTyping()
  if (!android || typing || !isOffered(next)) return null
  const href = appLink(pathname, window.location.href)
  if (!href) return null
  return (
    <div className="open-app">
      <a className="open-app-go" href={href}>
        Open in app
      </a>
      <button type="button" className="open-app-close" aria-label="Close" onClick={() => setVisit({ ...next, gone: true })}>
        <Icon name="x" />
      </button>
    </div>
  )
}
