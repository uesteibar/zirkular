import { useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import type { AgentRequest, AnswerDraft } from '../../replica/types'
import { Icon } from '../../ui/icons'
import { useMember } from '../../ui/people'
import { UploadChips } from '../UploadChips'
import { AnsweredView } from './answered'
import { approvalOf, keyedBlock, sendsOnPick, viewBlocks, type Keyed } from './blocks'
import { Controls, liveSummary, OwnWords, Primary, type OpenOption } from './controls'
import { summarize } from './draft'
import { takesApproveKeys, useFlow, useFlowKeys, type Flow } from './flow'
import { IssueLine } from './issueLine'
import { kindOf, mediaOf, optionKey, type Media } from './kind'
import { CompareView, DemoFrame, SANDBOX_TIP, Shot, TextBlock, Viewer } from './media'
import { AgentAv, Byline, KindTag, When } from './parts'
import { sendAnswer } from './send'

/** One request in the list: who asks and about what app, the goal, then the kind of answer and the issue. */
export function Row({ r, on, to, leaving }: { r: AgentRequest; on: boolean; to: string; leaving?: boolean }) {
  const k = kindOf(r)
  const a = r.state === 'pending' ? null : r.answer
  return (
    <Link className={'ib-item rq-row-a rq-row-d' + (on ? ' on' : '') + (r.state !== 'pending' ? ' done' : '')} to={to} data-item={r.id} aria-hidden={leaving || undefined}>
      <AgentAv r={r} />
      <div style={{ minWidth: 0 }}>
        <div className="ib-l1">
          <Byline r={r} />
          <When at={a ? a.at : r.created_at} />
        </div>
        <div className="ib-l2">{r.title}</div>
        {a ? (
          <div className="ib-l3 rq-said">
            <Icon name="check" size="sm" />
            <span>{summarize(r, a)}</span>
          </div>
        ) : r.state === 'withdrawn' ? (
          <div className="ib-l3 rq-said">
            <Icon name="x" size="sm" />
            <span>Withdrawn</span>
          </div>
        ) : (
          <div className="ib-l3 rq-row-meta">
            <Icon name={k.icon} size="sm" />
            <span className="rq-row-kind">{k.label}</span>
            <span className="key">{r.issue_key}</span>
          </div>
        )}
      </div>
    </Link>
  )
}

/** Who asks, about which app, what kind of answer; the issue as a line under it that opens in place. */
export function Head({ r, keys }: { r: AgentRequest; keys: boolean }) {
  return (
    <>
      <div className="rq-head rq-d-head">
        <AgentAv r={r} />
        <Byline r={r} logo={18} />
        <KindTag r={r} />
        <When at={r.created_at} long />
      </div>
      <IssueLine r={r} keys={keys} />
    </>
  )
}

/** A demo in the text as a still you open: the request stays short, the demo gets the full screen. */
function DemoTile({ m, onOpen }: { m: Extract<Media, { kind: 'demo' }>; onOpen: () => void }) {
  return (
    <figure className="rq-d-tile">
      <button className={'rq-d-tile-btn ' + m.frame} onClick={onOpen} aria-label={`Try ${m.label}`}>
        <DemoFrame attachment={m.attachment} title={m.label} frame={m.frame} live={false} />
        <span className="rq-thumb-badge">
          <Icon name="play" size="sm" />
          Try it
        </span>
      </button>
      <figcaption>
        {m.label}
        <span className="rq-d-sandbox" title={SANDBOX_TIP}>
          Sandboxed
        </span>
      </figcaption>
    </figure>
  )
}

/** The view blocks in the order the agent gave them: pictures and demos open the viewer. */
export function ViewFlow({ r, onOpen }: { r: AgentRequest; onOpen: (key: string) => void }) {
  const media = mediaOf(r)
  return (
    <>
      {r.blocks.map((v, i) => {
        const m = media.find((x) => x.key === `v${i}`)
        if (v.type === 'text') return <TextBlock key={i} text={v.text} />
        if (v.type === 'image' && m?.kind === 'image') return <Shot key={i} m={m} caption={v.caption} onOpen={() => onOpen(m.key)} />
        if (v.type === 'compare' && m?.kind === 'compare')
          return (
            <figure key={i} className="rq-compare-card">
              <div className="rq-compare-wrap">
                <CompareView a={m.a} b={m.b} mode="side" />
                <button className="rq-compare-open btn ghost sm" onClick={() => onOpen(m.key)}>
                  <Icon name="maximize-2" size="sm" />
                  Compare full screen
                </button>
              </div>
              {v.caption && <figcaption>{v.caption}</figcaption>}
            </figure>
          )
        if (v.type === 'demo' && m?.kind === 'demo') return <DemoTile key={i} m={m} onOpen={() => onOpen(m.key)} />
        return null
      })}
    </>
  )
}

/** Keys that apply to this request, for the hint line. `current` is the block the keys write into. */
export function keyHints(r: AgentRequest, hasMedia: boolean, current?: Keyed): ReactNode[] {
  const out: ReactNode[] = []
  const kb = current ?? keyedBlock(r)
  if (kb)
    out.push(
      <span key="n">
        <kbd>1</kbd>–<kbd>{Math.min(9, kb.options.length)}</kbd> {kb.type === 'multi' ? 'toggle' : sendsOnPick(r) ? 'answer' : 'pick'}
      </span>,
    )
  if (takesApproveKeys(r))
    out.push(
      <span key="ax">
        <kbd>A</kbd> approve <kbd>X</kbd> reject
      </span>,
    )
  else if (approvalOf(r))
    out.push(
      <span key="ap">
        <kbd>⌘</kbd>
        <kbd>↵</kbd> approve
      </span>,
    )
  else if (!sendsOnPick(r))
    out.push(
      <span key="s">
        <kbd>⌘</kbd>
        <kbd>↵</kbd> send
      </span>,
    )
  if (hasMedia)
    out.push(
      <span key="f">
        <kbd>F</kbd> view
      </span>,
    )
  out.push(
    <span key="w">
      <kbd>W</kbd> own words
    </span>,
  )
  return out
}

/** Pictures on their way up into the answer. */
function Uploads({ flow }: { flow: Flow }) {
  if (!flow.uploads.length) return null
  return (
    <ul className="composer-files" aria-label="Pictures for this answer">
      <UploadChips uploads={flow.uploads} />
    </ul>
  )
}

/** What is about to go, beside the button that sends it. A decision says only that a note goes with it. */
function AboutToGo({ flow }: { flow: Flow }) {
  const s = liveSummary(flow)
  const decision = !!approvalOf(flow.r) && !flow.uploads.length
  if (decision && !flow.draft.words.trim()) return <span className="sp" />
  const icon = decision ? 'message-square' : s.ready ? 'check' : null
  return (
    <span className={'rq-sum' + (decision || s.ready ? '' : ' muted')}>
      {icon && <Icon name={icon} size="sm" />}
      <span className="rq-sum-text">{decision ? 'With your note' : s.text}</span>
    </span>
  )
}

/** The answer, carried into the viewer: the decision next to the thing it is about. */
function Dock({ flow, onOpenOption }: { flow: Flow; onOpenOption?: OpenOption }) {
  const s = liveSummary(flow)
  return (
    <div className="rq-dock inline">
      <div className="rq-dock-scroll">
        <div className="rq-dock-title">{flow.r.title}</div>
        <Controls flow={flow} onOpenOption={onOpenOption} variantLayout="list" />
        <OwnWords flow={flow} />
        <Uploads flow={flow} />
      </div>
      <div className="rq-dock-foot">
        {!approvalOf(flow.r) && (
          <span className={'rq-sum' + (s.ready ? '' : ' muted')}>
            <span className="rq-sum-text">{s.text}</span>
          </span>
        )}
        <Primary flow={flow} compact />
      </div>
    </div>
  )
}

/** Whether a media item is the design picked in its own question. */
const isChosen = (flow: Flow, m: Media) => Object.entries(flow.draft.values).some(([block, v]) => v?.type === 'variants' && optionKey(block, v.option) === m.key)

type BodyProps = {
  r: AgentRequest
  /** Sends the answer; by default with a toast and Undo. */
  deliver?: (r: AgentRequest, body: AnswerDraft) => void
  onSent?: (r: AgentRequest) => void
  phone: boolean
  /** The request takes the keyboard (1–9, ⌘↵, W, F, A/X). */
  keys?: boolean
  /** What shows once the request is no longer pending, or to someone it does not ask. */
  done?: ReactNode
  /** Shows what the request is about without the controls: it asks someone else. */
  readOnly?: boolean
  /** What is typed stays when the body goes away, and is back when it returns. */
  remember?: boolean
}

/**
 * What to look at, then the controls with the decision right under them and what is about to go
 * beside the button; `done` once it is answered or withdrawn. The viewer opens over everything.
 */
export function DecisionBody({ r, deliver, onSent, phone, keys = true, done, readOnly, remember }: BodyProps) {
  const agent = useMember(r.from)
  const flow = useFlow(r, (req, body) => {
    if (deliver) deliver(req, body)
    else sendAnswer(req, body, agent?.short ?? 'the agent')
    onSent?.(req)
  }, remember)
  const media = mediaOf(r)
  const [view, setView] = useState<number | null>(null)
  const open = (key: string) => setView(Math.max(0, media.findIndex((m) => m.key === key)))
  const openOption: OpenOption = (block, option) => open(optionKey(block, option))
  const pending = r.state === 'pending' && !readOnly
  useFlowKeys(flow, { enabled: pending && keys, onView: media.length ? () => setView((v) => v ?? 0) : undefined })
  const decision = approvalOf(r)
  // A one-tap choice is its own action: the options send, so there is no button row to show.
  const actions = flow.showsSend
  const showKeys = keys && !phone
  const hints = showKeys && <div className="rq-hints rq-d-hints">{keyHints(r, media.length > 0, flow.keyed)}</div>
  return (
    <>
      {viewBlocks(r).length > 0 && (
        <div className="rq-a-view">
          <ViewFlow r={r} onOpen={open} />
        </div>
      )}
      {!pending ? (
        done
      ) : (
        <>
          <Controls flow={flow} onOpenOption={openOption} variantLayout="grid" keys={showKeys} />
          <OwnWords flow={flow} keys={showKeys} />
          <Uploads flow={flow} />
          {actions && (
            <div className={'rq-d-actions' + (decision ? ' decide' : '')}>
              <div className="rq-d-actions-row">
                <AboutToGo flow={flow} />
                <Primary flow={flow} />
              </div>
              {hints}
            </div>
          )}
          {!actions && hints}
        </>
      )}
      {view !== null && (
        <Viewer
          items={media}
          index={view}
          onIndex={setView}
          onClose={() => setView(null)}
          chosen={(m) => isChosen(flow, m)}
          dock={pending ? <Dock flow={flow} onOpenOption={openOption} /> : undefined}
        />
      )}
    </>
  )
}

function Withdrawn({ r }: { r: AgentRequest }) {
  return (
    <div className="rq-answered">
      <div className="rq-answered-head">
        <Icon name="x" size="sm" />
        <span>Withdrawn{r.withdrawal?.reason ? `: ${r.withdrawal.reason}` : ''}</span>
        {r.withdrawal && <When at={r.withdrawal.at} long />}
      </div>
    </div>
  )
}

export type DetailProps = Omit<BodyProps, 'done' | 'readOnly'> & {
  /** The receipt of the answer that opened this request, above it. */
  receipt?: ReactNode
  /** The answer went out and the request is folding away: nothing in it takes input. */
  closing?: boolean
}

/** One request in the inbox, read top to bottom. Answered, it shows the answer as sent and stays. */
export function Detail({ r, receipt, closing, phone, keys = true, ...rest }: DetailProps) {
  const showKeys = keys && !phone
  return (
    <div className={'ib-detail rq-a rq-d' + (receipt ? ' has-receipt' : '')} inert={closing || undefined}>
      {receipt}
      <div className="rq-a-inner rq-d-inner">
        <Head r={r} keys={showKeys} />
        <h1 className="rq-title">{r.title}</h1>
        <DecisionBody r={r} phone={phone} keys={keys} {...rest} done={r.answer ? <AnsweredView r={r} a={r.answer} /> : <Withdrawn r={r} />} />
      </div>
    </div>
  )
}
