import { useEffect, useRef, useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { api } from '../api'
import { useReplica } from '../replica/store'
import type { Member } from '../replica/types'
import { useSession } from '../session'
import { copyText } from '../ui/clipboard'
import { useCountdown } from '../ui/countdown'
import { connectPrompt } from './connectPrompt'
import { Chevron, Icon } from '../ui/icons'
import { Av } from '../ui/people'
import { useUi } from '../ui/state'
import { showToast } from '../ui/toast'
import { useEscapeLayer } from '../ui/useEscape'
import { firstIssuePicks, joinedOffer, STEP } from './getStarted'
import { path } from './routes'
import { openStep, personIn } from './useGetStarted'
import { useWorkspace, useWorkspaces } from './workspaces'

type Code = { code: string; expires_at: number }

const TITLE = 'Connect an agent'

function Copy({ text, disabled }: { text: string; disabled?: boolean }) {
  return (
    <button
      className="btn"
      disabled={disabled}
      onClick={() => void copyText(text).then((ok) => showToast(ok ? 'Copied' : 'Copy failed', ok ? 'copy' : 'x'))}
    >
      <Icon name="copy" size="sm" />
      Copy
    </button>
  )
}

/** The agent that appears after the sheet opened. Until the replica is caught up, who was there is not known. */
function useNewAgent() {
  const members = useReplica((s) => s.view.members)
  const caughtUp = useReplica((s) => s.caughtUp)
  const [known, setKnown] = useState<Set<string> | null>(null)
  if (!known && caughtUp) setKnown(new Set(Object.keys(members)))
  return known ? Object.values(members).find((m) => m.kind === 'agent' && !m.revoked_at && !known.has(m.id)) : undefined
}

/**
 * The next step of Get started once `agent` is in, when one is open. None over a New issue dialog: its draft is what
 * the person was doing, and they go back to it.
 */
function useOffer(agent: Member | undefined) {
  const me = useSession((s) => s.member!.id)
  const workspace = useWorkspace()
  const view = useReplica((s) => s.view)
  const writing = useUi((s) => !!s.newIssue)
  return agent && !writing ? joinedOffer(view, personIn(workspace, me), agent) : null
}

const OFFERS = {
  [STEP.project]: { button: 'New project', text: 'It does not see your personal project. Create one to share with it.' },
  [STEP.issue]: { button: 'New issue', text: 'Give it an issue to start with.' },
}

/** Close the sheet and start on the step it offered. */
function takeOffer(offer: keyof typeof OFFERS, agent: Member) {
  useUi.getState().setConnect(false)
  const picks = offer === STEP.issue ? firstIssuePicks(useReplica.getState().view, [agent]) : null
  if (picks) useUi.getState().openIssueFor(picks)
  else openStep(offer)
}

const COPIED_MS = 1400

/** The prompt, with the values an agent will read picked out. */
function PromptText({ text, marks }: { text: string; marks: string[] }) {
  const live = marks.filter(Boolean)
  if (!live.length) return <>{text}</>
  const esc = live.map((m) => m.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))
  const parts = text.split(new RegExp(`(${esc.join('|')})`))
  return (
    <>
      {parts.map((p, i) => (live.includes(p) ? <mark key={i}>{p}</mark> : <span key={i}>{p}</span>))}
    </>
  )
}

function Hand({ label, text, off, children }: { label: string; text: string; off?: boolean; children?: ReactNode }) {
  return (
    <div className={'hand' + (off ? ' off' : '')}>
      <div className="field-l">{label}</div>
      <div className="codebox">
        <div style={{ minWidth: 0 }}>{children}</div>
        <Copy text={text} disabled={off} />
      </div>
    </div>
  )
}

export function ConnectSheet() {
  const isTop = useEscapeLayer()
  const close = () => useUi.getState().setConnect(false)
  const [code, setCode] = useState<Code | null>(null)
  const [problem, setProblem] = useState<string | null>(null)
  const [copied, setCopied] = useState(false)
  const [hand, setHand] = useState(false)
  const [whole, setWhole] = useState(false)
  const joined = useNewAgent()
  const offer = useOffer(joined)
  const workspace = useWorkspace()?.name ?? ''
  // With one workspace there is no doubt which one the agent joins.
  const several = useWorkspaces((s) => s.list.length > 1)
  const title = several ? `${TITLE} to ${workspace}` : TITLE
  const sheet = useRef<HTMLDivElement>(null)
  const timer = useCountdown(code?.expires_at ?? null)
  const address = window.location.origin
  const expired = !!timer?.expired

  const newCode = () => {
    setCode(null)
    setProblem(null)
    api
      .createConnectCode()
      .then(setCode)
      .catch((e) => setProblem(e instanceof Error ? e.message : 'Could not create a code'))
  }

  useEffect(() => {
    let live = true
    api
      .createConnectCode()
      .then((c) => live && setCode(c))
      .catch((e) => live && setProblem(e instanceof Error ? e.message : 'Could not create a code'))
    return () => {
      live = false
    }
  }, [])

  useEffect(() => {
    sheet.current?.focus()
    // The sheet can lie over a dialog, which stays: Escape reaches nothing else.
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || !isTop()) return
      e.stopImmediatePropagation()
      close()
    }
    window.addEventListener('keydown', onKey, true)
    return () => window.removeEventListener('keydown', onKey, true)
  }, [isTop])

  const c = code?.code ?? '········'
  const prompt = connectPrompt({ workspace, address, code: c, expiresAt: code?.expires_at })
  const copy = () =>
    void copyText(prompt).then((ok) => {
      if (!ok) return showToast('Copy failed', 'x')
      setCopied(true)
      setTimeout(() => setCopied(false), COPIED_MS)
    })

  let body
  if (joined) {
    body = (
      <div className="connected">
        <Av member={joined} size="s72" />
        <h3>
          {joined.name} is connected{offer ? '' : ` to ${workspace}`}
        </h3>
        <p>{offer ? OFFERS[offer].text : 'It reads its feed from now on.'}</p>
        <div style={{ display: 'flex', gap: 8, justifyContent: 'center' }}>
          {offer ? (
            <>
              <button className="btn" onClick={close}>
                Done
              </button>
              <button className="btn primary" onClick={() => takeOffer(offer, joined)}>
                {OFFERS[offer].button}
              </button>
            </>
          ) : (
            <>
              <Link className="btn" to={path.member(joined.id)} onClick={close}>
                Open profile
              </Link>
              <button className="btn primary" onClick={close}>
                Done
              </button>
            </>
          )}
        </div>
      </div>
    )
  } else if (problem) {
    body = <p role="alert">{problem}</p>
  } else {
    const mcp = `{\n  "mcpServers": {\n    "zirkular": { "url": "${address}/mcp" }\n  }\n}`
    body = (
      <>
        <p>Paste this into your agent. It connects itself and gets its own token.</p>
        <div className={'prompt-wrap' + (whole ? ' whole' : '')}>
          <div className={'prompt' + (copied ? ' copied' : '') + (expired ? ' expired' : '')} data-testid="prompt">
            <PromptText text={prompt} marks={[c]} />
          </div>
          {!whole && (
            <button type="button" className="prompt-more" onClick={() => setWhole(true)}>
              Show all
            </button>
          )}
        </div>
        {expired ? (
          <button className="btn primary lg cn-copy" onClick={newCode}>
            New code
          </button>
        ) : (
          <button className="btn primary lg cn-copy" onClick={copy} disabled={!code}>
            <Icon name={copied ? 'check' : 'copy'} size="sm" />
            {copied ? 'Copied' : 'Copy prompt'}
          </button>
        )}
        <div className="wait" id="expiry">
          {expired ? (
            'Code expired'
          ) : (
            <>
              <span className="pulse" />
              {timer ? `Code expires in ${timer.text}` : 'Waiting for the agent'}
            </>
          )}
        </div>
        <button className="disclose" aria-expanded={hand} onClick={() => setHand((v) => !v)}>
          <Chevron open={hand} small />
          Set up by hand
        </button>
        {hand && (
          <div className="hand-b">
            <Hand label="Address" text={address} off={expired}>
              <div className="url">{address}</div>
            </Hand>
            <Hand label="One-time code" text={c} off={expired}>
              <div className="big sm">{c}</div>
            </Hand>
            <div className={'hand' + (expired ? ' off' : '')}>
              <div className="field-l">MCP config</div>
            <div className="codebox snip">
              <pre className="snippet">{mcp}</pre>
              <Copy text={mcp} disabled={expired} />
            </div>
            </div>
          </div>
        )}
      </>
    )
  }

  return (
    <>
      <div className="scrim cn-scrim" onClick={close} />
      <div ref={sheet} className="sheet cn-sheet" role="dialog" aria-modal="true" aria-label={title} tabIndex={-1}>
        <div className="sheet-h">
          <h2>{title}</h2>
          <button className="icon-btn" style={{ marginLeft: 'auto' }} onClick={close} aria-label="Close">
            <Icon name="x" />
          </button>
        </div>
        <div className="sheet-b">{body}</div>
      </div>
    </>
  )
}
