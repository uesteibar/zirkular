import { useEffect, useLayoutEffect, useRef } from 'react'
import { holdToasts, pressToast, useToast, type Toast } from './toast'
import { reducedMotion } from './state'
import { clearEdge, IN_THE_WAY, PHONE_QUERY } from './toast-lift'
import { Icon } from './icons'

const SLIDE_MS = 220
/** A finger lifts before the tap lands: the stack waits this long, so the tap finds the button where it was. */
const TOUCH_RELEASE_MS = 80

const holdOf = (pointerType: string) => (pointerType === 'touch' ? 'touch' : 'pointer')

/** The messages, stacked: mounted once, so that it is there before its first message and a screen reader reads it. */
export function ToastView() {
  const toasts = useToast((s) => s.toasts)
  const box = useRef<HTMLDivElement>(null)
  /** Where the focus was before it came into the stack. */
  const from = useRef<HTMLElement | null>(null)
  const release = useRef<ReturnType<typeof setTimeout>>(undefined)
  /** How high above the foot of the stack each message was drawn. */
  const places = useRef(new Map<string, number>())

  /** How far the stack is raised above its foot, and whether it must not move now. */
  const lift = useRef(0)
  const held = useRef(false)

  const place = () => {
    const el = box.current
    if (!el) return
    const r = el.getBoundingClientRect()
    let next = 0
    if (r.height && window.matchMedia(PHONE_QUERY).matches) {
      const foot = r.bottom + lift.current
      const obstacles = [...document.querySelectorAll(IN_THE_WAY)]
        .map((o) => o.getBoundingClientRect())
        .filter((o) => o.height && o.left < r.right && o.right > r.left)
      next = Math.round(foot - clearEdge(foot, r.height, obstacles))
    }
    if (next === lift.current) return
    lift.current = next
    el.style.translate = next ? `0 ${-next}px` : ''
  }

  // The page under the messages scrolls, grows and changes while they are up.
  const up = toasts.length > 0
  useEffect(() => {
    if (!up) return
    let frame = requestAnimationFrame(function follow() {
      if (!held.current) place()
      frame = requestAnimationFrame(follow)
    })
    return () => cancelAnimationFrame(frame)
  }, [up])

  const inside = (el: Element | null) => !!el && !!box.current?.contains(el)

  /** The focus leaves a message that goes: to another button of the stack, else back where it came from. */
  const moveFocus = (leaving: number) => {
    const other = box.current?.querySelector<HTMLElement>(`[data-toast]:not([data-toast="${leaving}"]) button:not(:disabled)`)
    const back = from.current?.isConnected ? from.current : document.getElementById('main')
    const to = other ?? back
    if (to && to === document.getElementById('main')) to.setAttribute('tabindex', '-1')
    to?.focus({ preventScroll: true })
    if (!inside(document.activeElement)) holdToasts('focus', false)
  }

  useLayoutEffect(() => {
    // Taken away under the keyboard (the change failed, the workspace was left).
    const at = document.activeElement
    const pill = inside(at) ? at!.closest<HTMLElement>('[data-toast]') : null
    if (pill && toasts.some((t) => String(t.id) === pill.dataset.toast && (t.leaving || t.vacated))) moveFocus(Number(pill.dataset.toast))
    else if (!inside(document.activeElement)) holdToasts('focus', false)

    place()

    // One that went leaves the others higher than they belong: they come down calmly, and take no press on the way.
    const now = new Map<string, number>()
    for (const el of box.current?.querySelectorAll<HTMLElement>('[data-toast]') ?? []) {
      const above = box.current!.offsetHeight - el.offsetTop - el.offsetHeight
      now.set(el.dataset.toast!, above)
      const fell = (places.current.get(el.dataset.toast!) ?? above) - above
      if (fell <= 0 || reducedMotion() || !el.animate) continue
      el.style.pointerEvents = 'none'
      const slide = el.animate([{ translate: `0 ${-fell}px` }, { translate: '0 0' }], { duration: SLIDE_MS, easing: 'ease-out' })
      slide.onfinish = slide.oncancel = () => el.style.removeProperty('pointer-events')
    }
    places.current = now
  }, [toasts])

  useEffect(
    () => () => {
      clearTimeout(release.current)
      holdToasts('pointer', false)
      holdToasts('touch', false)
      holdToasts('focus', false)
    },
    [],
  )

  const press = (t: Toast, byKeyboard: boolean) => {
    if (byKeyboard) moveFocus(t.id)
    // A click may focus its button, which would hold the stack for as long as the focus is left there.
    else if (inside(document.activeElement)) {
      const held = document.activeElement as HTMLElement
      held.blur()
      if (from.current?.isConnected) from.current.focus({ preventScroll: true })
    }
    pressToast(t)
  }

  return (
    <div
      ref={box}
      className="toasts"
      role="status"
      aria-atomic="false"
      onPointerEnter={(e) => {
        clearTimeout(release.current)
        held.current = true
        holdToasts(holdOf(e.pointerType), true)
      }}
      onPointerLeave={(e) => {
        held.current = false
        if (e.pointerType !== 'touch') return holdToasts('pointer', false)
        release.current = setTimeout(() => holdToasts('touch', false), TOUCH_RELEASE_MS)
      }}
      onPointerCancel={(e) => {
        held.current = false
        holdToasts(holdOf(e.pointerType), false)
      }}
      onFocus={(e) => {
        if (e.relatedTarget && !inside(e.relatedTarget)) from.current = e.relatedTarget as HTMLElement
        if (e.target.matches(':focus-visible')) holdToasts('focus', true)
      }}
      onBlur={(e) => {
        if (!inside(e.relatedTarget)) holdToasts('focus', false)
      }}
    >
      {toasts.map((t) => (
        <div key={t.id} data-toast={t.id} className={'toast' + (t.leaving ? ' out' : t.vacated ? ' gone' : '')} aria-hidden={t.vacated || undefined}>
          <Icon name={t.icon} />
          <span>{t.message}</span>
          {t.undo && (
            <button disabled={t.leaving || t.vacated} onClick={(e) => press(t, e.detail === 0)}>
              {!t.actionLabel && <Icon name="undo-2" size="sm" />}
              {t.actionLabel ?? 'Undo'}
            </button>
          )}
        </div>
      ))}
    </div>
  )
}
