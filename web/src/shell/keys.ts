import { useEffect, useRef } from 'react'
import { useLocation, useNavigate } from 'react-router'
import { togglePause } from '../replica/actions'
import { pauseOffered } from '../replica/select'
import { useReplica } from '../replica/store'
import { startEditing } from '../editor/editing'
import { boardStep, type BoardMove } from '../views/board/boardNav'
import { statusInView } from '../views/board/columnInView'
import { copyPageLink } from '../ui/clipboard'
import { QUIET_FOCUS_ATTR } from '../ui/layers'
import { useMenu } from '../ui/menu'
import { isMobile, useUi } from '../ui/state'
import { removeIssue } from '../views/removeIssue'
import { toggleLayout, wayBack } from '../views/saved/page'
import { isCopyLinkChord } from './copyLinkChord'
import { openIssueMenu, type IssueMenuKind } from './issueMenus'
import { isAt, issueAt, issuesPageAt, path, projectAt, ROUTE } from './routes'
import { requestNewIssue } from './Topbar'
import { chordPlace, placeOf } from './workspaceKeys'
import { openWorkspaceAt } from './WorkspaceSwitcher'
import { propertyAnchor } from './propertyAnchor'

const GO_WINDOW_MS = 900
const TOGGLE_SIDEBAR_KEY = '['
const PROPERTY_KEYS: Record<string, IssueMenuKind> = { s: 'status', a: 'assignee', l: 'labels', e: 'epic' }
const TYPING = /^(input|textarea|select)$/i
/** Where ⌘B is bold, also in the code of a text, which has none. */
const EDITOR = '[contenteditable="true"]'
const SELECTED = 'sel'
const HOVERABLE = '.row[data-key], .kcard[data-key]'
/** An open dialog may hold what someone typed. The finder holds nothing. */
const DIALOG = '[aria-modal="true"]:not(.palette)'

const MOVE_KEYS: Partial<Record<string, BoardMove>> = { j: 'down', k: 'up', ArrowDown: 'down', ArrowUp: 'up', ArrowLeft: 'left', ArrowRight: 'right' }
/** What answers Enter by itself. */
const CONTROL = 'a[href], button, summary, [role="button"], [role="link"]'
/** The app behind the first steps (Shell). Only the keys that change the workspace are still there. */
const PICTURE = '.app[inert]'
const LAYERS = '[role="dialog"], [role="alertdialog"], [role="menu"]'

/** Moves the focus from the card that has it, and returns the card now focused. */
function moveOnBoard(board: Element, from: HTMLElement, move: BoardMove) {
  const lanes = new Map<string, string[][]>()
  for (const cell of board.querySelectorAll<HTMLElement>('.kcell[data-lane]')) {
    const columns = lanes.get(cell.dataset.lane!) ?? []
    columns.push([...cell.querySelectorAll<HTMLElement>('.kcard[data-key]')].map((c) => c.dataset.key!))
    lanes.set(cell.dataset.lane!, columns)
  }
  // By element, not by key: an issue can be in more than one lane.
  const cards = [...board.querySelectorAll<HTMLElement>('.kcard[data-key]')]
  const at = cards.indexOf(from.closest<HTMLElement>('.kcard')!)
  const grid = [...lanes.values()]
  let n = 0
  const ids = grid.map((lane) => lane.map((cell) => cell.map(() => String(n++))))
  const to = boardStep(ids, at < 0 ? null : String(at), move)
  const card = to === null ? null : cards[Number(to)]!
  card?.focus({ preventScroll: true })
  card?.scrollIntoView?.({ block: 'nearest', inline: 'nearest' })
  return card
}

const isFinderChord = (e: KeyboardEvent) => (e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k'

/** The chords that work anywhere. While the app is a picture only the workspaces have theirs. True when `e` was one. */
function takeChord(e: KeyboardEvent): boolean {
  const place = chordPlace(e)
  if (place !== null) {
    if (!e.repeat && !document.querySelector(DIALOG)) openWorkspaceAt(place)
  } else if (document.querySelector(PICTURE)) return false
  else if (isFinderChord(e)) useUi.getState().setPalette(!useUi.getState().palette)
  else if (!isCopyLinkChord(e)) return false
  else if (!e.repeat) void copyPageLink()
  e.preventDefault()
  return true
}

/** Pages that handle their own keys, Esc included. */
const OWN_KEYS = [ROUTE.decisions, ROUTE.inbox]

/** Where a key leads after G. */
const GO_TO: Partial<Record<string, () => string>> = { d: () => path.decisions(), i: () => path.inbox(), p: () => path.pulse, m: () => path.my }

/** The layout of the page on screen; on another page of the project, that of its All issues. */
const swapLayout = (pathname: string, project: string) => toggleLayout(issuesPageAt(pathname) ?? { projectId: project, viewId: null })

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
    // The property keys act on the row or card the user did something with last: moved the mouse over it,
    // or focused it. A scroll under a still mouse is no move, so `mouseover` is not listened to.
    const onTake = (e: Event) => {
      const row = (e.target as Element).closest?.(HOVERABLE)
      if (row) hover.current = (row as HTMLElement).dataset.key ?? null
    }
    // Focus handed back after a pointer action is not the user's doing: it takes nothing from the mouse.
    const onFocus = (e: Event) => {
      if (!(e.target as Element).hasAttribute?.(QUIET_FOCUS_ATTR)) onTake(e)
    }
    document.addEventListener('pointermove', onTake)
    document.addEventListener('focusin', onFocus)

    const onKey = (e: KeyboardEvent) => {
      const mod = e.metaKey || e.ctrlKey
      const ui = useUi.getState()
      // Before the guards below: these work while typing, and with the palette, a menu or a dialog open.
      if (takeChord(e) || document.querySelector(PICTURE)) return
      if (ui.palette || ui.connect || ui.newIssue || useMenu.getState().menu) return
      const project = projectAt(here.current)
      if (mod && e.key.toLowerCase() === 'b' && project && !(e.target as Element).closest(EDITOR)) {
        e.preventDefault()
        swapLayout(here.current, project)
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
        const page = GO_TO[e.key]
        if (page) void navigate(page())
        const place = placeOf(e)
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
        requestNewIssue(statusInView())
        return
      }
      if (e.key === TOGGLE_SIDEBAR_KEY && !isMobile()) {
        e.preventDefault()
        ui.toggleSideRail()
        return
      }
      if (e.key === 'Escape') {
        // A dialog's Escape closes the dialog; the page behind it stays.
        if (e.defaultPrevented || document.querySelector(DIALOG)) return
        if (openIssue) {
          const i = useReplica.getState().view.issues[openIssue]
          void navigate(i ? wayBack(i.project_id) : path.decisions())
        } else if (isAt(ROUTE.decision, route)) void navigate(path.decisions())
        return
      }
      if (OWN_KEYS.some((r) => isAt(r, route, true))) return

      const issueKey = openIssue ?? hover.current
      const kind = PROPERTY_KEYS[e.key]
      if (kind && issueKey) {
        // The menu hangs from the property's control; a property the card or row does not show hangs from the card or row.
        const row = openIssue ? null : document.querySelector(`.row[data-key="${issueKey}"], .kcard[data-key="${issueKey}"]`)
        const anchor = openIssue ? propertyAnchor(kind) : (row?.querySelector(`[data-menu="${kind}"]`) ?? row)
        if (anchor) {
          e.preventDefault()
          openIssueMenu(kind, issueKey, anchor)
          return
        }
      }
      // Enter on the card or row that has the focus opens it; on a control it does what the control does.
      if (e.key === 'Enter') {
        if (e.defaultPrevented) return
        if (t.matches('.content .kcard, .content .row')) t.click()
        else if (!t.closest(CONTROL) && selected.current >= 0) document.querySelectorAll<HTMLElement>('.content .row')[selected.current]?.click()
        return
      }
      const move = MOVE_KEYS[e.key]
      const board = document.querySelector('.content .bgrid')
      if (board && move && !e.defaultPrevented && !t.closest(LAYERS)) {
        const card = moveOnBoard(board, t, move)
        if (card) {
          e.preventDefault()
          hover.current = card.dataset.key ?? null
        }
        return
      }
      const rows = [...document.querySelectorAll<HTMLElement>('.content .row')]
      if (rows.length && (move === 'up' || move === 'down')) {
        e.preventDefault()
        const step = move === 'down' ? 1 : -1
        selected.current = Math.min(rows.length - 1, Math.max(0, selected.current + step))
        rows.forEach((r, k) => r.classList.toggle(SELECTED, k === selected.current))
        const row = rows[selected.current]!
        row.scrollIntoView({ block: 'nearest' })
        hover.current = row.dataset.key ?? null
        // Focus left on a row or its control would answer Enter for a row no longer selected.
        if (t.closest('.content .row')) row.focus({ preventScroll: true })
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
      document.removeEventListener('pointermove', onTake)
      document.removeEventListener('focusin', onFocus)
      document.removeEventListener('keydown', onKey)
    }
  }, [navigate])
}
