import { useEffect, useRef, useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { api } from '../api'
import { useReplica } from '../replica/store'
import { copyText } from '../ui/clipboard'
import { connectPrompt } from './connectPrompt'
import { Chevron, Icon } from '../ui/icons'
import { Av } from '../ui/people'
import { useUi } from '../ui/state'
import { showToast } from '../ui/toast'
import { path } from './routes'

const TICK_MS = 1000

type Code = { code: string; expires_at: number }

function useCountdown(until: number | null) {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), TICK_MS)
    return () => clearInterval(t)
  }, [])
  if (until === null) return null
  const left = Math.max(0, until - now)
  const ss = String(Math.floor(left / 1000) % 60).padStart(2, '0')
  return { left, text: `${Math.floor(left / 60000)}:${ss}` }
}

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

/** The agent that appears after the sheet opened. */
function useNewAgent() {
  const known = useRef(new Set(Object.keys(useReplica.getState().view.members)))
  return useReplica((s) => Object.values(s.view.members).find((m) => m.kind === 'agent' && !m.revoked_at && !known.current.has(m.id)))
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
  const close = () => useUi.getState().setConnect(false)
  const [code, setCode] = useState<Code | null>(null)
  const [problem, setProblem] = useState<string | null>(null)
  const [copied, setCopied] = useState(false)
  const [hand, setHand] = useState(false)
  const [whole, setWhole] = useState(false)
  const joined = useNewAgent()
  const timer = useCountdown(code?.expires_at ?? null)
  const address = window.location.origin
  const expired = !!timer && timer.left <= 0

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
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && close()
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])

  const c = code?.code ?? '········'
  const prompt = connectPrompt({ address, code: c, expiresAt: code?.expires_at })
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
        <h3>{joined.name} is connected</h3>
        <p>It reads its feed from now on.</p>
        <div style={{ display: 'flex', gap: 8, justifyContent: 'center' }}>
          <Link className="btn" to={path.member(joined.id)} onClick={close}>
            Open profile
          </Link>
          <button className="btn primary" onClick={close}>
            Done
          </button>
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
      <div className="scrim" onClick={close} />
      <div className="sheet" role="dialog" aria-modal="true" aria-label="Connect an agent">
        <div className="sheet-h">
          <h2>Connect an agent</h2>
          <button className="icon-btn" style={{ marginLeft: 'auto' }} onClick={close} aria-label="Close">
            <Icon name="x" />
          </button>
        </div>
        <div className="sheet-b">{body}</div>
      </div>
    </>
  )
}
