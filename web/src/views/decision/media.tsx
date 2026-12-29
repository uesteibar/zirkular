import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { attachmentUrl } from '../../api'
import type { DemoFrame as Frame, Pane } from '../../replica/types'
import { Icon } from '../../ui/icons'
import { Rich } from '../../ui/rich'
import { isMobile } from '../../ui/state'
import { useEscapeLayer, whenTopLayer } from '../../ui/useEscape'
import { useDemoUrl } from './demoUrl'
import { typing } from './flow'
import type { Media } from './kind'
import { FIT, panBy, toggleZoom, zoomAt, type Box, type View } from './zoom'

export function TextBlock({ text }: { text: string }) {
  return (
    <div className="rq-text">
      <Rich text={text} />
    </div>
  )
}

/** Fits a box of w×h into its parent, scaled down, never up beyond `max`. */
function useFit(w: number, h: number, max = 1) {
  const ref = useRef<HTMLDivElement>(null)
  const [scale, setScale] = useState(0)
  useLayoutEffect(() => {
    const el = ref.current
    if (!el) return
    const measure = () => {
      const { width, height } = el.getBoundingClientRect()
      if (!width || !height) return
      setScale(Math.min(max, width / w, height / h))
    }
    measure()
    const ro = new ResizeObserver(measure)
    ro.observe(el)
    return () => ro.disconnect()
  }, [w, h, max])
  return { ref, scale }
}

/** The width and height a demo is drawn at before it is scaled to fit. */
export const FRAME: Record<Frame, { w: number; h: number }> = { phone: { w: 390, h: 780 }, desktop: { w: 1100, h: 680 } }

export const SANDBOX_TIP = 'Runs in an isolated frame: no network, no cookies, no access to Zirkular'

/**
 * The agent's HTML, isolated: it loads from a ticket URL whose page is sandboxed by its own CSP,
 * inside a frame that allows scripts and nothing else. No same origin, no cookies, no network.
 * `live=false`: a still, not focusable, that takes no pointer.
 */
export function DemoFrame({ attachment, title, frame, max = 1, live = true }: { attachment: string; title: string; frame: Frame; max?: number; live?: boolean }) {
  const { w, h } = FRAME[frame]
  const { ref, scale } = useFit(w, h, max)
  const src = useDemoUrl(attachment)
  return (
    <div className={'rq-demo-fit ' + frame} ref={ref}>
      <div className="rq-demo-box" style={{ width: w * scale, height: h * scale }}>
        {scale > 0 && src && (
          <iframe
            className="rq-demo-frame"
            title={title}
            sandbox="allow-scripts"
            referrerPolicy="no-referrer"
            src={src}
            tabIndex={live ? 0 : -1}
            style={{ width: w, height: h, transform: `scale(${scale})`, pointerEvents: live ? undefined : 'none' }}
          />
        )}
      </div>
    </div>
  )
}

export function Img({ attachment, alt, className, src }: { attachment: string; alt: string; className?: string; src?: string }) {
  return <img className={className} src={src ?? attachmentUrl(attachment)} alt={alt} draggable={false} />
}

export function CompareView({ a, b, mode }: { a: Pane; b: Pane; mode: 'side' | 'swipe' }) {
  const [at, setAt] = useState(50)
  const [ratio, setRatio] = useState<string | undefined>()
  if (mode === 'side')
    return (
      <div className="rq-compare side">
        {[a, b].map((s, i) => (
          <figure key={i}>
            <figcaption>
              <span className="rq-ab">{i ? 'B' : 'A'}</span>
              {s.label}
            </figcaption>
            <Img attachment={s.attachment} alt={s.label} />
          </figure>
        ))}
      </div>
    )
  // The two pictures are laid over each other; the box takes the first one's shape once it loads.
  return (
    <div className="rq-compare swipe" style={ratio ? { aspectRatio: ratio } : undefined}>
      <img
        src={attachmentUrl(b.attachment)}
        alt={b.label}
        draggable={false}
        onLoad={(e) => setRatio(`${e.currentTarget.naturalWidth} / ${e.currentTarget.naturalHeight}`)}
      />
      <img className="top" src={attachmentUrl(a.attachment)} alt={a.label} draggable={false} style={{ clipPath: `inset(0 ${100 - at}% 0 0)` }} />
      <span className="rq-swipe-line" style={{ left: `${at}%` }} aria-hidden="true">
        <span className="knob">
          <Icon name="move-horizontal" size="sm" />
        </span>
      </span>
      <span className="rq-swipe-tag l">
        <span className="rq-ab">A</span>
        {a.label}
      </span>
      <span className="rq-swipe-tag r">
        <span className="rq-ab">B</span>
        {b.label}
      </span>
      <input type="range" min={0} max={100} value={at} onChange={(e) => setAt(Number(e.target.value))} aria-label={`Show more of ${a.label} or ${b.label}`} />
    </div>
  )
}

export function Seg<T extends string>({ value, options, onChange, label }: { value: T; options: { id: T; label: string; icon?: string }[]; onChange: (v: T) => void; label: string }) {
  return (
    <div className="rq-seg" role="radiogroup" aria-label={label}>
      {options.map((o) => (
        <button key={o.id} role="radio" aria-checked={value === o.id} className={value === o.id ? 'on' : ''} onClick={() => onChange(o.id)} title={o.label}>
          {o.icon && <Icon name={o.icon} size="sm" />}
          {(!o.icon || options.length < 3) && <span>{o.label}</span>}
        </button>
      ))}
    </div>
  )
}

/** A picture in the flow of the request: opens the viewer. */
export function Shot({ m, onOpen, caption }: { m: Extract<Media, { kind: 'image' }>; onOpen: () => void; caption?: string }) {
  return (
    <figure className="rq-shot">
      <button className="rq-shot-btn" onClick={onOpen} aria-label={`View ${m.label} larger`}>
        <Img attachment={m.attachment} alt={m.label} />
        <span className="rq-expand" aria-hidden="true">
          <Icon name="maximize-2" size="sm" />
        </span>
      </button>
      {caption && <figcaption>{caption}</figcaption>}
    </figure>
  )
}

const TAP_MOVE_PX = 10
const TAP_MS = 250
const DOUBLE_TAP_MS = 300

type Point = { x: number; y: number }
const mid = (a: Point, b: Point): Point => ({ x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 })
const dist = (a: Point, b: Point) => Math.hypot(a.x - b.x, a.y - b.y)

/**
 * Pinch to zoom, drag to pan, double tap (or click, with a mouse) to zoom in and back.
 * `catcher`: a layer over the content takes the touches, for content that would swallow
 * them itself (a demo's frame).
 */
function Zoomable({ children, catcher = false }: { children: ReactNode; catcher?: boolean }) {
  const ref = useRef<HTMLDivElement>(null)
  const [view, setView] = useState<View>(FIT)
  const viewRef = useRef(view)
  viewRef.current = view
  const pointers = useRef(new Map<number, Point>())
  const gesture = useRef<{ start: Point; at: number; moved: boolean } | null>(null)
  const lastTap = useRef<{ at: number; p: Point } | null>(null)

  const box = (): Box => ({ w: ref.current?.offsetWidth ?? 0, h: ref.current?.offsetHeight ?? 0 })
  const local = (e: React.PointerEvent): Point => {
    const r = ref.current!.parentElement!.getBoundingClientRect()
    return { x: e.clientX - r.left, y: e.clientY - r.top }
  }

  const down = (e: React.PointerEvent) => {
    e.currentTarget.setPointerCapture(e.pointerId)
    const p = local(e)
    pointers.current.set(e.pointerId, p)
    gesture.current = pointers.current.size === 1 ? { start: p, at: e.timeStamp, moved: false } : { start: p, at: e.timeStamp, ...gesture.current, moved: true }
  }
  const move = (e: React.PointerEvent) => {
    const before = pointers.current.get(e.pointerId)
    if (!before) return
    const p = local(e)
    const ps = [...pointers.current.values()]
    if (gesture.current && dist(gesture.current.start, p) > TAP_MOVE_PX) gesture.current.moved = true
    if (pointers.current.size === 2) {
      const other = ps.find((q) => q !== before)!
      const m0 = mid(before, other)
      const m1 = mid(p, other)
      const zoomed = zoomAt(viewRef.current, dist(p, other) / (dist(before, other) || 1), m1.x, m1.y, box())
      setView(panBy(zoomed, m1.x - m0.x, m1.y - m0.y, box()))
    } else if (pointers.current.size === 1 && viewRef.current.scale > 1) {
      setView(panBy(viewRef.current, p.x - before.x, p.y - before.y, box()))
    }
    pointers.current.set(e.pointerId, p)
  }
  const up = (e: React.PointerEvent) => {
    const p = pointers.current.get(e.pointerId)
    pointers.current.delete(e.pointerId)
    const g = gesture.current
    if (!p || pointers.current.size || !g) return
    gesture.current = null
    if (g.moved || e.timeStamp - g.at > TAP_MS) return
    const last = lastTap.current
    if (e.pointerType === 'mouse' || (last && e.timeStamp - last.at < DOUBLE_TAP_MS && dist(last.p, p) < TAP_MOVE_PX * 3)) {
      lastTap.current = null
      setView(toggleZoom(viewRef.current, p.x, p.y, box()))
    } else lastTap.current = { at: e.timeStamp, p }
  }
  const handlers = { onPointerDown: down, onPointerMove: move, onPointerUp: up, onPointerCancel: up }
  const zoomed = view.scale > 1
  return (
    <div className={'rq-zoom-area' + (zoomed ? ' zoomed' : '')}>
      <div
        ref={ref}
        className="rq-zoom"
        style={{ transform: `translate(${view.x}px, ${view.y}px) scale(${view.scale})` }}
        {...(catcher ? {} : handlers)}
      >
        {children}
      </div>
      {catcher && <div className="rq-zoom-catch" {...handlers} aria-hidden="true" />}
    </div>
  )
}

type Touch = 'try' | 'zoom'

const PHONE_MQ = '(max-width: 760px)'

/**
 * The full-screen viewer for a request's media. ← → page through, Esc closes. `dock` is the
 * answer, carried along so the human decides while looking. On a phone a demo has two modes:
 * Try (touches go to the demo) and Zoom (pinch and pan over it).
 */
export function Viewer({ items, index, onIndex, onClose, dock, chosen }: { items: Media[]; index: number; onIndex: (i: number) => void; onClose: () => void; dock?: ReactNode; chosen?: (m: Media) => boolean }) {
  const m = items[index]
  const [compare, setCompare] = useState<'side' | 'swipe'>('side')
  const [touch, setTouch] = useState<Touch>('try')
  const [phone] = useState(() => window.matchMedia(PHONE_MQ).matches || isMobile())
  const [dockOpen, setDockOpen] = useState(!phone)
  const ref = useRef({ index, onIndex, onClose, n: items.length })
  ref.current = { index, onIndex, onClose, n: items.length }
  useEffect(() => setTouch('try'), [index])
  const isTop = useEscapeLayer()
  useEffect(() => {
    const onKey = whenTopLayer(isTop, (e: KeyboardEvent) => {
      if (typing(e.target)) return
      const { index: i, onIndex: go, onClose: close, n } = ref.current
      if (e.key === 'Escape') {
        e.stopPropagation()
        close()
      } else if (e.key === 'ArrowRight' && i < n - 1) go(i + 1)
      else if (e.key === 'ArrowLeft' && i > 0) go(i - 1)
    })
    window.addEventListener('keydown', onKey, true)
    const prev = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    return () => {
      window.removeEventListener('keydown', onKey, true)
      document.body.style.overflow = prev
    }
  }, [isTop])
  if (!m) return null
  return createPortal(
    <div className={'rq-viewer' + (dock ? ' has-dock' : '') + (dockOpen ? ' dock-open' : '')} role="dialog" aria-modal="true" aria-label={m.label}>
      <div className="rq-viewer-main">
        <div className="rq-viewer-top">
          <button className="btn ghost icon" onClick={onClose} aria-label="Close" title="Close · Esc">
            <Icon name="x" />
          </button>
          <span className="rq-viewer-title">
            {chosen?.(m) && <Icon name="check" size="sm" />}
            <span className="rq-viewer-label">{m.label}</span>
          </span>
          {items.length > 1 && (
            <span className="rq-viewer-count num">
              {index + 1} / {items.length}
            </span>
          )}
          <span className="sp" />
          {m.kind === 'compare' && (
            <Seg
              label="Compare as"
              value={compare}
              onChange={setCompare}
              options={[
                { id: 'side', label: 'Side by side', icon: 'columns-2' },
                { id: 'swipe', label: 'Swipe', icon: 'move-horizontal' },
              ]}
            />
          )}
          {m.kind === 'demo' && phone && (
            <Seg
              label="Touch"
              value={touch}
              onChange={setTouch}
              options={[
                { id: 'try', label: 'Try', icon: 'pointer' },
                { id: 'zoom', label: 'Zoom', icon: 'zoom-in' },
              ]}
            />
          )}
          {m.kind === 'demo' && (
            <span className="rq-sandbox" title={SANDBOX_TIP}>
              Sandboxed
            </span>
          )}
        </div>
        <div className={'rq-viewer-stage ' + m.kind} key={m.key}>
          {m.kind === 'image' ? (
            <Zoomable>
              <Img className="rq-media-img" attachment={m.attachment} alt={m.label} src={m.src} />
            </Zoomable>
          ) : m.kind === 'compare' ? (
            <CompareView a={m.a} b={m.b} mode={compare} />
          ) : phone ? (
            <Zoomable catcher={touch === 'zoom'}>
              <DemoFrame attachment={m.attachment} title={m.label} frame={m.frame} />
            </Zoomable>
          ) : (
            <DemoFrame attachment={m.attachment} title={m.label} frame={m.frame} />
          )}
        </div>
        {items.length > 1 && (
          <>
            <button className="rq-viewer-nav prev" onClick={() => onIndex(index - 1)} disabled={index === 0} aria-label="Previous">
              <Icon name="chevron-left" />
            </button>
            <button className="rq-viewer-nav next" onClick={() => onIndex(index + 1)} disabled={index === items.length - 1} aria-label="Next">
              <Icon name="chevron-right" />
            </button>
            <div className="rq-viewer-dots" aria-hidden="true">
              {items.map((x, i) => (
                <span key={x.key} className={i === index ? 'on' : ''} />
              ))}
            </div>
          </>
        )}
      </div>
      {dock && (
        <aside className="rq-viewer-dock">
          {phone && (
            <button className="rq-dock-handle" onClick={() => setDockOpen((o) => !o)} aria-expanded={dockOpen} aria-label={dockOpen ? 'Hide the answer' : 'Show the answer'}>
              <span />
            </button>
          )}
          {dock}
        </aside>
      )}
    </div>,
    document.body,
  )
}
