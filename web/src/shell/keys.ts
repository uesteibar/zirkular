import { useEffect, useRef } from 'react'
import { useLocation, useNavigate } from 'react-router'
import { togglePause } from '../replica/actions'
import { pauseOffered } from '../replica/select'
import { useReplica } from '../replica/store'
import { startEditing } from '../editor/editing'
import { copyPageLink } from '../ui/clipboard'
import { useMenu } from '../ui/menu'
import { isMobile, useUi } from '../ui/state'
import { removeIssue } from '../views/removeIssue'
import { isCopyLinkChord } from './copyLinkChord'
import { openIssueMenu, type IssueMenuKind } from './issueMenus'
import { isAt, issueAt, path, projectAt, ROUTE } from './routes'
import { requestNewIssue } from './Topbar'
import { chordPlace, placeOf } from './workspaceKeys'
import { openWorkspaceAt } from './WorkspaceSwitcher'

const GO_WINDOW_MS = 900
const TOGGLE_SIDEBAR_KEY = '['
const PROPERTY_KEYS: Record<string, IssueMenuKind> = { s: 'status', a: 'assignee', l: 'labels', e: 'epic' }
const TYPING = /^(input|textarea|select)$/i
const SELECTED = 'sel'
const HOVERABLE = '.row[data-key], .kcard[data-key]'
/** An open dialog may hold what someone typed. The finder holds nothing. */
const DIALOG = '[aria-modal="true"]:not(.palette)'

/** Pages that handle their own keys, Esc included. */
const OWN_KEYS = [ROUTE.decisions, ROUTE.inbox]

/** The app-wide keyboard shortcuts. Views with their own keys (Decisions, the Inbox) handle those themselves. */
export function useGlobalKeys() {
  const navigate = useNavigate()
  const { pathname } = useLocation()
  const here = useRef(pathname)
  here.current = pathname
  const hover = useRef<string | null>(null)
  const selected = useRef(-1)
  const goPending = useRef(false)

  useEffect(() => {
    selected.current = -1
  }, [pathname])

  useEffect(() => {
    const onOver = (e: MouseEvent) => {
      const row = (e.target as Element).closest?.(HOVERABLE)
      if (row) hover.current = (row as HTMLElement).dataset.key ?? null
    }
    document.addEventListener('mouseover', onOver)

    const onKey = (e: KeyboardEvent) => {
      const mod = e.metaKey || e.ctrlKey
      const ui = useUi.getState()
      if (mod && e.key.toLowerCase() === 'k') {
        e.preventDefault()
        ui.setPalette(!ui.palette)
        return
      }
      // Before the guards below: it works while typing, and with the palette, a menu or a dialog open.
      if (isCopyLinkChord(e)) {
        e.preventDefault()
        if (!e.repeat) void copyPageLink()
        return
      }
      const place = chordPlace(e)
      if (place !== null) {
        e.preventDefault()
        if (!e.repeat && !document.querySelector(DIALOG)) openWorkspaceAt(place)
        return
      }
      if (ui.palette || ui.connect || ui.newIssue || useMenu.getState().menu) return
      const project = projectAt(here.current)
      if (mod && e.key.toLowerCase() === 'b' && project) {
        e.preventDefault()
        ui.toggleLayout(project)
        return
      }
      const t = e.target as HTMLElement
      if (TYPING.test(t.tagName) || t.isContentEditable) {
        if (e.key === 'Escape') t.blur()
        return
      }
      if (mod && e.key === 'Backspace' && issueAt(here.current)) {
        e.preventDefault()
        removeIssue(issueAt(here.current)!, navigate)
        return
      }
      if (mod || e.altKey) return
      const route = here.current
      const openIssue = issueAt(route)
      if (goPending.current) {
        goPending.current = false
        if (e.key === 'd') void navigate(path.decisions())
        if (e.key === 'i') void navigate(path.inbox())
        if (e.key === 'p') void navigate(path.pulse)
        if (e.key === 'm') void navigate(path.my)
        const place = placeOf(e.key)
        if (place !== null) {
          // Decisions and the Inbox listen on the window: a digit there answers the request on the page.
          e.stopPropagation()
          e.preventDefault()
          openWorkspaceAt(place)
        }
        return
      }
      if (e.key === 'g') {
        goPending.current = true
        setTimeout(() => (goPending.current = false), GO_WINDOW_MS)
        return
      }
      if (e.key === 'c') {
        e.preventDefault()
        requestNewIssue()
        return
      }
      if (e.key === TOGGLE_SIDEBAR_KEY && !isMobile()) {
        e.preventDefault()
        ui.toggleSideRail()
        return
      }
      if (e.key === 'Escape') {
        if (openIssue) {
          const i = useReplica.getState().view.issues[openIssue]
          void navigate(i ? path.project(i.project_id, i.epic_id) : path.decisions())
        } else if (isAt(ROUTE.decision, route)) void navigate(path.decisions())
        return
      }
      if (OWN_KEYS.some((r) => isAt(r, route, true))) return

      const issueKey = openIssue ?? hover.current
      const kind = PROPERTY_KEYS[e.key]
      if (kind && issueKey) {
        const scope = openIssue
          ? document.querySelector(window.innerWidth <= 760 ? '.mprops' : '.props')
          : document.querySelector(`.row[data-key="${issueKey}"], .kcard[data-key="${issueKey}"]`)
        // The menu hangs from the property's control; a property the card or row does not show hangs from the card or row.
        const anchor = scope?.querySelector(`[data-menu="${kind}"]`) ?? scope
        if (anchor) {
          e.preventDefault()
          openIssueMenu(kind, issueKey, anchor)
          return
        }
      }
      const rows = [...document.querySelectorAll<HTMLElement>('.content .row')]
      if (rows.length && ['j', 'k', 'ArrowDown', 'ArrowUp'].includes(e.key)) {
        e.preventDefault()
        const step = e.key === 'j' || e.key === 'ArrowDown' ? 1 : -1
        selected.current = Math.min(rows.length - 1, Math.max(0, selected.current + step))
        rows.forEach((r, k) => r.classList.toggle(SELECTED, k === selected.current))
        const row = rows[selected.current]!
        row.scrollIntoView({ block: 'nearest' })
        hover.current = row.dataset.key ?? null
        return
      }
      if (e.key === 'Enter' && selected.current >= 0) {
        rows[selected.current]?.click()
        return
      }
      if (openIssue && (e.key === 't' || e.key === 'd')) {
        e.preventDefault()
        startEditing(e.key === 't' ? 'title' : 'description')
        return
      }
      if (openIssue && e.key === 'p' && pauseOffered(useReplica.getState().view, openIssue)) void togglePause(openIssue)
    }
    document.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('mouseover', onOver)
      document.removeEventListener('keydown', onKey)
    }
  }, [navigate])
}
