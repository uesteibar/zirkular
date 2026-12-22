import { useRef, useState } from 'react'
import type { AnswerBlock, BlockValue } from '../../replica/types'
import { useAutoGrow } from '../../ui/autogrow'
import { Icon } from '../../ui/icons'
import { useMember } from '../../ui/people'
import { answerBlocks, approvalOf, ordered, sendsOnPick } from './blocks'
import { changeCount, wordDiff, type DiffPiece } from './diff'
import { formatValue, isPrefixUnit, payloadOf, summarize } from './draft'
import type { Flow } from './flow'
import { DemoFrame, Img } from './media'
import { commitNumber, commitRange, commitRangeTo, parseTyped, typedTextToShow } from './typed'

type B<K extends AnswerBlock['type']> = Extract<AnswerBlock, { type: K }>

const KEYED_OPTIONS = 9

const Key = ({ n }: { n: number }) => (n < KEYED_OPTIONS ? <kbd className="rq-key">{n + 1}</kbd> : null)

const Rec = () => <span className="rq-rec">Recommended</span>

const DRAFT_ICON = (b: B<'draft'>) => (b.format === 'email' ? 'mail' : 'file-text')
const DRAFT_LABEL = (b: B<'draft'>) => b.label ?? (b.format === 'email' ? 'Email' : 'Draft')

export function ChoiceCtl({ b, flow, keys = true }: { b: B<'choice'>; flow: Flow; keys?: boolean }) {
  const v = flow.draft.values[b.id]
  const sentValue = flow.sent?.values?.[b.id]
  const sel = v?.type === 'choice' ? v.option : sentValue?.type === 'choice' ? sentValue.option : undefined
  const direct = sendsOnPick(flow.r)
  return (
    <div className="rq-opts" role="radiogroup" aria-label={b.label ?? flow.r.title}>
      {ordered(b.options).map((o, i) => (
        <button key={o.id} role="radio" aria-checked={sel === o.id} className={'rq-opt' + (sel === o.id ? ' on' : '') + (flow.sent && sel === o.id ? ' sent' : '')} onClick={() => flow.pickIn(b, i)}>
          {flow.sent && sel === o.id ? <Icon name="check" size="sm" className="rq-sent-ck" /> : keys ? <Key n={i} /> : <span className="rq-radio" />}
          <span className="rq-opt-body">
            <span className="rq-opt-label">
              {o.label}
              {o.recommended && <Rec />}
            </span>
            {o.detail && <span className="rq-opt-detail">{o.detail}</span>}
          </span>
          {direct && <Icon name="corner-down-left" size="sm" className="rq-opt-go" />}
        </button>
      ))}
    </div>
  )
}

export function MultiCtl({ b, flow, keys = true }: { b: B<'multi'>; flow: Flow; keys?: boolean }) {
  const v = flow.draft.values[b.id]
  const ids = v?.type === 'multi' ? v.options : []
  const full = b.max !== undefined && ids.length >= b.max
  const recommended = b.options.filter((o) => o.recommended).map((o) => o.id)
  return (
    <div className="rq-opts" role="group" aria-label={b.label ?? flow.r.title}>
      {ordered(b.options).map((o, i) => {
        const on = ids.includes(o.id)
        return (
          <button key={o.id} role="checkbox" aria-checked={on} disabled={!on && full} className={'rq-opt multi' + (on ? ' on' : '')} onClick={() => flow.pickIn(b, i)}>
            <span className="rq-check">{on && <Icon name="check" size="sm" />}</span>
            <span className="rq-opt-body">
              <span className="rq-opt-label">
                {o.label}
                {o.recommended && <Rec />}
              </span>
              {o.detail && <span className="rq-opt-detail">{o.detail}</span>}
            </span>
            {keys && <Key n={i} />}
          </button>
        )
      })}
      <div className="rq-opts-foot">
        <span className="num">
          {ids.length} of {b.options.length} picked
          {b.max !== undefined && b.max < b.options.length && ` · at most ${b.max}`}
        </span>
        {recommended.length > 0 && (b.max === undefined || recommended.length <= b.max) && (
          <button className="rq-link" onClick={() => flow.set(b.id, { type: 'multi', options: recommended })}>
            Pick the recommended
          </button>
        )}
        {ids.length > 0 && (
          <button className="rq-link" onClick={() => flow.set(b.id, { type: 'multi', options: [] })}>
            Clear
          </button>
        )}
      </div>
    </div>
  )
}

const DEFAULT_STEP = 1
const at = (n: number, lo: number, hi: number) => (hi > lo ? ((n - lo) / (hi - lo)) * 100 : 0)

type Typed = { text: string; at: number }

/**
 * A number field that shows what is typed while it has focus. Each keystroke that parses is committed
 * (`commitOf` says to what); a change from elsewhere wins, and on blur the committed value shows again.
 */
function TypedField({ value, commitOf, onCommit, label }: { value: number; commitOf: (n: number) => number; onCommit: (n: number) => void; label: string }) {
  const [typed, setTyped] = useState<Typed | null>(null)
  const fallback = String(value)
  const shown = typed ? typedTextToShow(typed.text, typed.at, value, fallback, commitOf) : fallback
  return (
    <input
      inputMode="decimal"
      value={shown}
      onChange={(e) => {
        const text = e.target.value
        setTyped({ text, at: value })
        const n = parseTyped(text)
        if (n !== null) onCommit(n)
      }}
      onBlur={() => setTyped(null)}
      aria-label={label}
    />
  )
}

export function NumberCtl({ b, flow }: { b: B<'number'>; flow: Flow }) {
  const v = flow.draft.values[b.id]
  const step = b.step ?? DEFAULT_STEP
  const value = v?.type === 'number' ? v.value : (b.suggested ?? b.min)
  const commitOf = (n: number) => commitNumber(n, b.min, b.max, step)
  const setN = (n: number) => flow.set(b.id, { type: 'number', value: commitOf(n) })
  const label = b.label ?? 'Value'
  return (
    <div className="rq-num">
      <div className="rq-num-row">
        <div className="rq-stepper">
          <button onClick={() => setN(value - step)} disabled={value <= b.min} aria-label="Less">
            <Icon name="minus" size="sm" />
          </button>
          <label className="rq-num-field">
            <TypedField value={value} commitOf={commitOf} onCommit={setN} label={label} />
            {b.unit && <span>{b.unit}</span>}
          </label>
          <button onClick={() => setN(value + step)} disabled={value >= b.max} aria-label="More">
            <Icon name="plus" size="sm" />
          </button>
        </div>
      </div>
      <div className="rq-slider">
        <div className="rq-track">
          <span className="fill" style={{ width: `${at(value, b.min, b.max)}%` }} />
          {b.suggested !== undefined && <span className="mark" style={{ left: `${at(b.suggested, b.min, b.max)}%` }} title={`Suggested: ${formatValue(b.suggested, b.unit)}`} />}
        </div>
        <input type="range" min={b.min} max={b.max} step={step} value={value} onChange={(e) => setN(Number(e.target.value))} aria-label={label} />
        <div className="rq-scale num">
          <span>{formatValue(b.min, b.unit)}</span>
          {b.suggested !== undefined && <span>Suggested {formatValue(b.suggested, b.unit)}</span>}
          <span>{formatValue(b.max, b.unit)}</span>
        </div>
      </div>
    </div>
  )
}

export function RangeCtl({ b, flow }: { b: B<'range'>; flow: Flow }) {
  const v = flow.draft.values[b.id]
  const step = b.step ?? DEFAULT_STEP
  const lo = v?.type === 'range' ? v.min : b.min
  const hi = v?.type === 'range' ? v.max : b.max
  const put = (a: number, z: number) => {
    const [min, max] = commitRange(a, z, b.min, b.max, step)
    flow.set(b.id, { type: 'range', min, max })
  }
  const prefix = isPrefixUnit(b.unit)
  const suffix = b.unit && !prefix ? <span>{b.unit}</span> : null
  const s = b.suggested
  return (
    <div className="rq-num">
      <div className="rq-num-row">
        <label className="rq-num-field boxed">
          <span className="lbl">From</span>
          {prefix && <span>{b.unit}</span>}
          <TypedField value={lo} commitOf={(n) => commitRange(n, hi, b.min, b.max, step)[0]} onCommit={(n) => put(n, hi)} label="From" />
          {suffix}
        </label>
        <span className="rq-dash">–</span>
        <label className="rq-num-field boxed">
          <span className="lbl">To</span>
          {prefix && <span>{b.unit}</span>}
          <TypedField value={hi} commitOf={(n) => commitRangeTo(lo, n, b.min, b.max, step)[1]} onCommit={(n) => flow.set(b.id, { type: 'range', min: lo, max: commitRangeTo(lo, n, b.min, b.max, step)[1] })} label="To" />
          {suffix}
        </label>
        {s && (lo !== s[0] || hi !== s[1]) && (
          <button className="rq-link" onClick={() => put(s[0], s[1])}>
            Use suggested
          </button>
        )}
      </div>
      <div className="rq-slider two">
        <div className="rq-track">
          {s && <span className="band" style={{ left: `${at(s[0], b.min, b.max)}%`, width: `${at(s[1], b.min, b.max) - at(s[0], b.min, b.max)}%` }} />}
          <span className="fill" style={{ left: `${at(lo, b.min, b.max)}%`, width: `${at(hi, b.min, b.max) - at(lo, b.min, b.max)}%` }} />
        </div>
        <input type="range" min={b.min} max={b.max} step={step} value={lo} onChange={(e) => put(Math.min(Number(e.target.value), hi), hi)} aria-label="From" />
        <input type="range" min={b.min} max={b.max} step={step} value={hi} onChange={(e) => put(lo, Math.max(Number(e.target.value), lo))} aria-label="To" />
        <div className="rq-scale num">
          <span>{formatValue(b.min, b.unit)}</span>
          {s && (
            <span>
              Suggested {formatValue(s[0], b.unit)}–{formatValue(s[1], b.unit)}
            </span>
          )}
          <span>{formatValue(b.max, b.unit)}</span>
        </div>
      </div>
    </div>
  )
}

export type VariantLayout = 'grid' | 'list'

/** Design options as cards: a picture or a still of the demo, the label, and a way to look closer. */
export function VariantsCtl({ b, flow, onOpen, layout = 'grid', keys = true }: { b: B<'variants'>; flow: Flow; onOpen?: (optionId: string) => void; layout?: VariantLayout; keys?: boolean }) {
  const v = flow.draft.values[b.id]
  const sel = v?.type === 'variants' ? v.option : undefined
  return (
    <div className={'rq-variants ' + layout} role="radiogroup" aria-label={b.label ?? flow.r.title}>
      {ordered(b.options).map((o, i) => (
        <div key={o.id} className={'rq-variant' + (sel === o.id ? ' on' : '')}>
          <button className="rq-variant-pick" role="radio" aria-checked={sel === o.id} onClick={() => flow.pickIn(b, i)}>
            {(o.image || o.demo) && (
              <span className={'rq-variant-media' + (o.demo && !o.image ? ' demo ' + (o.frame ?? 'desktop') : '')}>
                {o.image ? <Img attachment={o.image} alt={o.label} /> : <DemoFrame attachment={o.demo!} title={o.label} frame={o.frame ?? 'desktop'} live={false} />}
              </span>
            )}
            <span className="rq-variant-text">
              <span className="rq-opt-label">
                {keys ? <Key n={i} /> : <span className="rq-radio" />}
                {o.label}
                {o.recommended && <Rec />}
              </span>
              {o.detail && <span className="rq-opt-detail">{o.detail}</span>}
            </span>
          </button>
          {onOpen && (o.image || o.demo) && (
            <button className="rq-variant-open" onClick={() => onOpen(o.id)} aria-label={`Open ${o.label}`} title={o.demo ? 'Try it' : 'View larger'}>
              <Icon name={o.demo ? 'play' : 'maximize-2'} size="sm" />
              {o.demo ? 'Try' : ''}
            </button>
          )}
        </div>
      ))}
    </div>
  )
}

export function TextCtl({ b, flow }: { b: B<'free_text'>; flow: Flow }) {
  const v = flow.draft.values[b.id]
  const text = v?.type === 'free_text' ? v.text : ''
  const ref = useRef<HTMLTextAreaElement>(null)
  useAutoGrow(ref, text)
  return (
    <textarea
      ref={ref}
      className="rq-field big"
      rows={3}
      placeholder={b.placeholder ?? 'Your answer…'}
      value={text}
      onChange={(e) => flow.set(b.id, { type: 'free_text', text: e.target.value })}
      aria-label={b.label ?? 'Your answer'}
    />
  )
}

/** The marks of a diff: `ins` for what was added, `del` for what was removed. */
export function DiffPieces({ pieces }: { pieces: DiffPiece[] }) {
  return pieces.map((p, i) =>
    p.op === 'same' ? <span key={i}>{p.text}</span> : p.op === 'add' ? <ins key={i}>{p.text}</ins> : <del key={i}>{p.text}</del>,
  )
}

export function DiffView({ before, after }: { before: string; after: string }) {
  return (
    <div className="rq-diff">
      <DiffPieces pieces={wordDiff(before, after)} />
    </div>
  )
}

export function draftState(b: B<'draft'>, v: BlockValue | undefined) {
  const text = v?.type === 'draft' ? (v.text ?? b.text) : b.text
  return { text, changes: changeCount(b.text, text) }
}

/** The draft as a document you write in. "Show changes" swaps the editor for the diff. */
export function DraftDoc({ b, flow }: { b: B<'draft'>; flow: Flow }) {
  const { text, changes } = draftState(b, flow.draft.values[b.id])
  const [diff, setDiff] = useState(false)
  const ref = useRef<HTMLTextAreaElement>(null)
  useAutoGrow(ref, text)
  const put = (t: string) => flow.set(b.id, { type: 'draft', approved: true, text: t })
  return (
    <div className={'rq-doc ' + (b.format ?? 'plain') + (changes ? ' changed' : '')}>
      <div className="rq-doc-head">
        <Icon name={DRAFT_ICON(b)} size="sm" />
        <span className="rq-doc-label">{DRAFT_LABEL(b)}</span>
        <span className="sp" />
        {changes > 0 ? (
          <>
            <span className="rq-doc-count num">
              {changes} change{changes === 1 ? '' : 's'}
            </span>
            <button className="rq-link" onClick={() => setDiff((d) => !d)} aria-pressed={diff}>
              {diff ? 'Edit' : 'Show changes'}
            </button>
            <button className="rq-link" onClick={() => put(b.text)}>
              Reset
            </button>
          </>
        ) : (
          <span className="rq-doc-hint">
            <Icon name="pencil" size="sm" />
            Click to edit
          </span>
        )}
      </div>
      {b.meta && b.meta.length > 0 && (
        <div className="rq-doc-meta">
          {b.meta.map((m) => (
            <div key={m.label}>
              <span>{m.label}</span>
              <span>{m.value}</span>
            </div>
          ))}
        </div>
      )}
      {diff ? (
        <DiffView before={b.text} after={text} />
      ) : (
        <textarea ref={ref} className="rq-doc-text" value={text} onChange={(e) => put(e.target.value)} spellCheck aria-label={DRAFT_LABEL(b)} />
      )}
    </div>
  )
}

const plural = (n: number, one: string) => `${n} ${one}${n === 1 ? '' : 's'}`

/** Approve and Reject; the label says when the approval carries edits. */
export function Decide({ flow, compact }: { flow: Flow; compact?: boolean }) {
  const b = approvalOf(flow.r)!
  const changes = b.type === 'draft' ? draftState(b, flow.draft.values[b.id]).changes : 0
  const approve = changes
    ? compact
      ? `Approve · ${plural(changes, 'change')}`
      : `Approve with ${plural(changes, 'change')}`
    : b.type === 'draft'
      ? 'Approve as written'
      : 'Approve'
  return (
    <div className="rq-decide">
      <button className={'btn' + (flow.sent?.approved === false ? ' sent' : '')} onClick={() => flow.decide(false)} title={b.type === 'approval' ? 'Reject · X' : 'Reject'}>
        <Icon name="x" size="sm" />
        Reject
      </button>
      <button className={'btn primary' + (flow.sent?.approved ? ' sent' : '')} onClick={() => flow.decide(true)} title="Approve · ⌘↵">
        <Icon name="check" size="sm" />
        {approve}
      </button>
    </div>
  )
}

/** The free-text exit every request has. Filled, it answers instead of the controls; on an approval it is the note. */
export function OwnWords({ flow, keys = true }: { flow: Flow; keys?: boolean }) {
  const approval = !!approvalOf(flow.r)
  const onlyText = answerBlocks(flow.r).every((b) => b.type === 'free_text')
  const agent = useMember(flow.r.from)
  const ref = useRef<HTMLTextAreaElement | null>(null)
  useAutoGrow(ref, flow.draft.words)
  if (onlyText) return null
  if (!flow.wordsOpen)
    return (
      <button className="rq-words-open" onClick={flow.openWords}>
        <Icon name="message-square" size="sm" />
        {approval ? 'Add a note' : 'Answer in your own words instead'}
        {keys && <kbd>W</kbd>}
      </button>
    )
  return (
    <div className={'rq-words' + (flow.draft.words.trim() ? ' filled' : '')}>
      <textarea
        ref={(el) => {
          ref.current = el
          flow.wordsRef.current = el
        }}
        className="rq-field"
        rows={2}
        placeholder={approval ? `A note for ${agent?.short ?? 'the agent'}…` : `Tell ${agent?.short ?? 'the agent'} in your own words…`}
        value={flow.draft.words}
        onChange={(e) => flow.setWords(e.target.value)}
        aria-label={approval ? 'Note' : 'Your own words'}
      />
      <div className="rq-words-hint">
        {approval ? 'Goes with your decision.' : flow.draft.words.trim() ? 'Your words replace the choices above.' : 'Instead of the choices above, if none fits.'}
      </div>
    </div>
  )
}

/** The current answer in a few words, or what is still missing. */
export function liveSummary(flow: Flow): { text: string; ready: boolean } {
  if (flow.draft.words.trim() && !approvalOf(flow.r)) return { text: 'Your own words', ready: true }
  if (flow.missing.length) {
    const b = answerBlocks(flow.r).find((x) => x.id === flow.missing[0])!
    const need = b.type === 'multi' ? `Pick at least ${b.min ?? 1}` : b.type === 'free_text' ? 'Write your answer' : 'Pick one'
    return { text: need, ready: false }
  }
  return { text: summarize(flow.r, payloadOf(flow.r, flow.draft)), ready: true }
}

export function SendButton({ flow }: { flow: Flow }) {
  const { ready } = liveSummary(flow)
  return (
    <button className="btn primary" disabled={!ready} onClick={() => flow.send()}>
      Send
      <span className="rq-kbds" aria-hidden="true">
        <kbd>⌘</kbd>
        <kbd>↵</kbd>
      </span>
    </button>
  )
}

/** The primary action at the end of a request: Send, Approve/Reject, or nothing for a lone choice. */
export function Primary({ flow, compact }: { flow: Flow; compact?: boolean }) {
  if (approvalOf(flow.r)) return <Decide flow={flow} compact={compact} />
  if (sendsOnPick(flow.r) && !flow.draft.words.trim()) return null
  return <SendButton flow={flow} />
}

/**
 * Every answer block in order, with its label. A plain approval has no control: its buttons are the answer.
 * Only the block the keys write into paints its 1–9; the others are a plain list, and touching one moves them.
 */
export function Controls({ flow, onOpenOption, variantLayout, keys = true }: { flow: Flow; onOpenOption?: (id: string) => void; variantLayout?: VariantLayout; keys?: boolean }) {
  const words = !!flow.draft.words.trim()
  return (
    <div className={'rq-controls' + (words && !approvalOf(flow.r) ? ' dim' : '')}>
      {answerBlocks(flow.r).map((b) => {
        if (b.type === 'approval') return null
        const on = b.id === flow.keyed?.id
        const k = keys && on
        const body =
          b.type === 'choice' ? (
            <ChoiceCtl b={b} flow={flow} keys={k} />
          ) : b.type === 'multi' ? (
            <MultiCtl b={b} flow={flow} keys={k} />
          ) : b.type === 'number' ? (
            <NumberCtl b={b} flow={flow} />
          ) : b.type === 'range' ? (
            <RangeCtl b={b} flow={flow} />
          ) : b.type === 'variants' ? (
            <VariantsCtl b={b} flow={flow} onOpen={onOpenOption} layout={variantLayout} keys={k} />
          ) : b.type === 'free_text' ? (
            <TextCtl b={b} flow={flow} />
          ) : (
            <DraftDoc b={b} flow={flow} />
          )
        const label = b.type !== 'draft' ? b.label : undefined
        return (
          <section key={b.id} className={'rq-block ' + b.type} onPointerEnter={() => flow.touch(b.id)} onFocus={() => flow.touch(b.id)}>
            {label && <h3 className="rq-block-label">{label}</h3>}
            {body}
          </section>
        )
      })}
    </div>
  )
}

export { DRAFT_ICON, DRAFT_LABEL }
