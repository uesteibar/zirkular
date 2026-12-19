import { useEffect, useMemo, useRef, useState } from 'react'
import { useSearchParams } from 'react-router'
import { useShallow } from 'zustand/react/shallow'
import { useReplica } from '../../replica/store'
import type { AgentRequest, LogEvent, Member } from '../../replica/types'
import { useSession } from '../../session'
import { Sep, Topbar } from '../../shell/Topbar'
import { Icon, StatusIcon } from '../../ui/icons'
import { AvLink, Mention, NameLink } from '../../ui/people'
import { abs, rel, relLong, useNow } from '../../ui/time'
import { KIND } from '../../replica/reducer'
import { STATUS_LABEL } from '../../replica/select'
import { askers, bundlesOf } from '../../views/requestGroups'
import type { ActivityItem } from '../../views/activity'
import { foldBundles } from './bundles'
import { BundleCard, OPEN_LINE, SingleCard, type Deliver, type Variant } from './Cards'
import { buildCases, extraRequest, type Case, type Cast } from './fixtures'
import { mockMedia, type MockMedia } from './media'
import './mock.css'

const VARIANTS: Variant[] = ['a', 'b']
const NBSP = '\u00a0'

/** The same scroll and flash the issue page gives a request the banner points at. */
function jumpTo(id: string) {
  const block = document.getElementById(`req-${id}`)
  if (!block) return
  block.scrollIntoView({ block: 'center', behavior: 'smooth' })
  block.querySelector('.card')?.animate([{ boxShadow: '0 0 0 4px #e4e4e8' }, { boxShadow: '0 0 0 0 #e4e4e8' }], { duration: 1200, easing: 'cubic-bezier(.22,1,.36,1)' })
}

/** One banner per bundle that waits for me, one per request that is alone. */
function MockBanners({ rs, me }: { rs: AgentRequest[]; me: string }) {
  const bundles = bundlesOf(rs)
  const inBundle = new Set(bundles.flat().map((r) => r.id))
  const rows = [
    ...bundles.filter((b) => b.some((r) => r.state === 'pending' && r.to === me)).map((b) => ({ first: b[0]!, waiting: b.filter((r) => r.state === 'pending'), all: b })),
    ...rs.filter((r) => r.state === 'pending' && r.to === me && !inBundle.has(r.id)).map((r) => ({ first: r, waiting: [r], all: [r] })),
  ].sort((a, b) => a.first.created_at - b.first.created_at)
  return (
    <>
      {rows.map(({ first, waiting, all }) => {
        const ids = askers(waiting)
        return (
          <div className="banner" key={first.id}>
            <span className="ev-in">
              {ids.map((id, i) => (
                <span key={id}>
                  {i > 0 && (i === ids.length - 1 ? ' and ' : ', ')}
                  <Mention id={id} />
                </span>
              ))}{' '}
              {ids.length > 1 ? 'ask' : 'asks'} you to decide{waiting.length > 1 ? ` ${waiting.length} requests` : `: ${first.title}`}
              {NBSP}
              <span data-tip={abs(first.created_at)}>· {relLong(first.created_at)}</span>
            </span>
            <button
              className="btn"
              onClick={() => {
                jumpTo(all[0]!.id)
                window.dispatchEvent(new CustomEvent(OPEN_LINE, { detail: { bundle: all[0]!.id, id: waiting[0]!.id } }))
              }}
            >
              Answer
            </button>
          </div>
        )
      })}
    </>
  )
}

const eventOf = (r: AgentRequest): LogEvent => ({ seq: r.created_at, at: r.created_at, actor: r.from, kind: KIND.requestCreated, issue_key: r.issue_key, payload: { id: r.id } })

/** The activity of a case: a comment, a status line, then the requests as the real page would fold them. */
function CaseTimeline({ c, rs, me, variant, deliver }: { c: Case; rs: AgentRequest[]; me: string; variant: Variant; deliver: Deliver }) {
  const byId = useMemo(() => Object.fromEntries(rs.map((r) => [r.id, r])), [rs])
  const oldest = Math.min(...rs.map((r) => r.created_at))
  const items = useMemo(() => {
    const asked: ActivityItem[] = [...rs].sort((a, b) => a.created_at - b.created_at).map((r) => ({ kind: 'request', ev: eventOf(r), requestId: r.id }))
    return foldBundles(asked, byId)
  }, [rs, byId])
  const human = me
  return (
    <div className="tl-list">
      <div className="block">
        <AvLink id={human} size="s28" />
        <div className="card">
          <div className="card-h">
            <NameLink id={human} />
            <span data-tip={abs(oldest - 3600_000)}>· {rel(oldest - 3600_000)}</span>
          </div>
          <div className="card-b">
            <p>Picking this up once the open questions are settled. {c.issue} can go to review after that.</p>
          </div>
        </div>
      </div>
      <div className="ev">
        <AvLink id={human} size="s16" />
        <span className="ev-in">
          <NameLink id={human} /> moved it from{' '}
          <span className="ev-in">
            <StatusIcon status="todo" />
            Todo
          </span>{' '}
          to{' '}
          <span className="ev-in">
            <StatusIcon status="in_progress" />
            <b>{STATUS_LABEL.in_progress}</b>
          </span>{' '}
          <span className="t" data-tip={abs(oldest - 1800_000)}>· {rel(oldest - 1800_000)}</span>
        </span>
      </div>
      {items.map((item) =>
        item.kind === 'bundle' ? (
          <BundleCard key={'b-' + item.requestIds[0]} rs={item.requestIds.map((id) => byId[id]!)} variant={variant} deliver={deliver} />
        ) : item.kind === 'request' ? (
          <SingleCard key={item.requestId} r={byId[item.requestId]!} me={me} deliver={deliver} />
        ) : null,
      )}
    </div>
  )
}

function CaseView({ c, rs, me, variant, deliver, solo }: { c: Case; rs: AgentRequest[]; me: string; variant: Variant; deliver: Deliver; solo: boolean }) {
  return (
    <section className="zm-case" data-case={c.id} aria-label={c.title}>
      <header className="zm-case-h">
        <span className="zm-case-n">Case {c.id}</span>
        <b>{c.title}</b>
        <span>{c.note}</span>
      </header>
      <MockBanners rs={rs} me={me} />
      <section className="tl" aria-label="Activity">
        <div className="tl-h">
          <h2>Activity</h2>
        </div>
        <CaseTimeline c={c} rs={rs} me={me} variant={variant} deliver={deliver} />
      </section>
      {!solo && <div className="zm-gap" />}
    </section>
  )
}

/** The pill in the top bar and its menu: variant, case, and the two dev-only actions. */
function Pill({ variant, setVariant, only, setOnly, addRequest, reset }: { variant: Variant; setVariant: (v: Variant) => void; only: string | null; setOnly: (c: string | null) => void; addRequest: () => void; reset: () => void }) {
  const [open, setOpen] = useState(false)
  const root = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (!open) return
    const on = (e: PointerEvent) => !root.current?.contains(e.target as Node) && setOpen(false)
    const key = (e: KeyboardEvent) => e.key === 'Escape' && setOpen(false)
    window.addEventListener('pointerdown', on)
    window.addEventListener('keydown', key)
    return () => {
      window.removeEventListener('pointerdown', on)
      window.removeEventListener('keydown', key)
    }
  }, [open])
  return (
    <div className="zm-pill-wrap" ref={root}>
      <button className="zm-pill" onClick={() => setOpen((o) => !o)} aria-expanded={open}>
        <span className="zm-dot" />
        Mock · ZIR-59 · {variant.toUpperCase()}
        <Icon name="chevron-down" size="sm" />
      </button>
      {open && (
        <div className="zm-menu" role="menu">
          <div className="zm-menu-t">Variant</div>
          <div className="zm-seg">
            {VARIANTS.map((v) => (
              <button key={v} className={v === variant ? 'on' : ''} onClick={() => setVariant(v)}>
                {v.toUpperCase()} · {v === 'a' ? 'Lines' : 'All open'}
              </button>
            ))}
          </div>
          <div className="zm-menu-t">Case</div>
          <div className="zm-seg wrap">
            <button className={only === null ? 'on' : ''} onClick={() => setOnly(null)}>
              All
            </button>
            {['1', '2', '3', '4', '5', '6', '7'].map((id) => (
              <button key={id} className={only === id ? 'on' : ''} onClick={() => setOnly(id)}>
                {id}
              </button>
            ))}
          </div>
          <div className="zm-menu-t">Dev</div>
          <button className="zm-item" onClick={addRequest}>
            Add a request to case 2’s bundle
          </button>
          <button className="zm-item" onClick={reset}>
            Reset the answers
          </button>
        </div>
      )}
    </div>
  )
}

function useCast(): Cast | null {
  const me = useSession((s) => s.member?.id)
  const agents = useReplica(useShallow((s) => Object.values(s.view.members).filter((m: Member) => m.kind === 'agent').map((m) => m.id)))
  if (!me || !agents.length) return null
  return { me, tenex: agents[0]!, forge: agents[1] ?? agents[0]! }
}

export function MockZir59() {
  const cast = useCast()
  const [media, setMedia] = useState<MockMedia | null | undefined>(undefined)
  useEffect(() => {
    void mockMedia().then(setMedia)
  }, [])
  if (!cast || media === undefined) return <Topbar crumbs={<span>Mock · ZIR-59</span>} />
  return <Mock cast={cast} media={media} />
}

function Mock({ cast, media }: { cast: Cast; media: MockMedia | null }) {
  useNow()
  const [params, setParams] = useSearchParams()
  const variant: Variant = params.get('v') === 'b' ? 'b' : 'a'
  const only = params.get('case')
  const now = useRef(Date.now()).current
  const initial = useMemo(() => buildCases(cast, now, media), [cast, now, media])
  const [state, setState] = useState<Record<string, AgentRequest[]>>(() => Object.fromEntries(initial.map((c) => [c.id, c.requests])))
  const added = useRef(0)

  const setParam = (k: string, v: string | null) =>
    setParams((p) => {
      const next = new URLSearchParams(p)
      if (v === null) next.delete(k)
      else next.set(k, v)
      return next
    })

  const deliverFor =
    (caseId: string): Deliver =>
    (r, a) =>
      setState((s) => ({ ...s, [caseId]: s[caseId]!.map((x) => (x.id === r.id ? { ...x, state: 'answered', answer: { ...a, at: Date.now(), by: cast.me } } : x)) }))

  const shown = initial.filter((c) => !only || c.id === only)
  return (
    <>
      <Topbar
        crumbs={
          <>
            <span>Mock</span>
            <Sep />
            <span>ZIR-59 · bundled decisions</span>
          </>
        }
        right={
          <Pill
            variant={variant}
            setVariant={(v) => setParam('v', v)}
            only={only}
            setOnly={(c) => setParam('case', c)}
            addRequest={() => setState((s) => ({ ...s, '2': [...s['2']!, extraRequest(cast, Date.now(), ++added.current)] }))}
            reset={() => setState(Object.fromEntries(initial.map((c) => [c.id, c.requests])))}
          />
        }
      />
      <div className="content">
        <div className="issue-inner zm-page">
          {shown.map((c) => (
            <CaseView key={c.id} c={c} rs={state[c.id]!} me={cast.me} variant={variant} deliver={deliverFor(c.id)} solo={shown.length === 1} />
          ))}
        </div>
      </div>
    </>
  )
}
