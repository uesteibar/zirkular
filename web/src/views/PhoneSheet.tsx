import { useEffect, useRef, useState } from 'react'
import { api, type Device, type PairingCode } from '../api'
import { copyText } from '../ui/clipboard'
import { useCountdown } from '../ui/countdown'
import { Icon } from '../ui/icons'
import { Qr } from '../ui/Qr'
import { showToast } from '../ui/toast'

/** How often the open sheet asks for the device list, to see the phone arrive. */
const POLL_MS = 3000
const SERVER_PARAM = 'server'

const problemOf = (e: unknown) => (e instanceof Error ? e.message : 'Could not create a code')

/** The server the phone will sign in to, as the pairing link names it. */
const serverOf = (url: string) => new URL(url).searchParams.get(SERVER_PARAM) ?? window.location.origin

/** The device that appears after the sheet saw the list for the first time. */
function useNewDevice(devices: Device[] | null) {
  const known = useRef<Set<string> | null>(null)
  if (devices && !known.current) known.current = new Set(devices.map((d) => d.id))
  return devices?.find((d) => !known.current?.has(d.id))
}

/** "Connect a phone": a QR code and a one-time code the Zirkular app redeems for its own token. */
export function PhoneSheet({ devices, onPoll, onClose }: { devices: Device[] | null; onPoll: () => void; onClose: () => void }) {
  const [code, setCode] = useState<PairingCode | null>(null)
  const [problem, setProblem] = useState<string | null>(null)
  const timer = useCountdown(code?.expires_at ?? null)
  const expired = !!timer?.expired
  const joined = useNewDevice(devices)

  const newCode = () => {
    setCode(null)
    setProblem(null)
    api
      .createPairingCode()
      .then(setCode)
      .catch((e) => setProblem(problemOf(e)))
  }

  useEffect(() => {
    let live = true
    api
      .createPairingCode()
      .then((c) => live && setCode(c))
      .catch((e) => live && setProblem(problemOf(e)))
    return () => {
      live = false
    }
  }, [])

  useEffect(() => {
    if (joined) return
    const t = setInterval(onPoll, POLL_MS)
    return () => clearInterval(t)
  }, [joined, onPoll])

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose()
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])

  let body
  if (joined) {
    body = (
      <div className="connected">
        <span className="phone-mark">
          <Icon name="smartphone" />
        </span>
        <h3>{joined.name} is connected</h3>
        <p>It signs in as you until you revoke it.</p>
        <button className="btn primary" onClick={onClose}>
          Done
        </button>
      </div>
    )
  } else if (problem) {
    body = <p role="alert">{problem}</p>
  } else {
    const c = code?.code ?? '···-···'
    body = (
      <>
        <p>Scan this with the Zirkular app on your phone. It signs in as you, with a token of its own.</p>
        <div className="qr-wrap">{code ? <Qr text={code.url} label="Pairing code" off={expired} /> : <div className="qr-slot" />}</div>
        <div className="field-l">Or type the code</div>
        <div className={'codebox' + (expired ? ' off' : '')}>
          <div style={{ minWidth: 0 }}>
            <div className="big">{c}</div>
            <div className="sub">{code ? serverOf(code.url) : window.location.origin}</div>
          </div>
          <button
            className="btn"
            disabled={!code || expired}
            onClick={() => void copyText(c).then((ok) => showToast(ok ? 'Copied' : 'Copy failed', ok ? 'copy' : 'x'))}
          >
            <Icon name="copy" size="sm" />
            Copy
          </button>
        </div>
        {expired && (
          <button className="btn primary lg cn-copy" onClick={newCode}>
            New code
          </button>
        )}
        <div className="wait" id="expiry">
          {expired ? (
            'Code expired'
          ) : (
            <>
              <span className="pulse" />
              {timer ? `Code expires in ${timer.text}` : 'Getting a code'}
            </>
          )}
        </div>
      </>
    )
  }

  return (
    <>
      <div className="scrim" onClick={onClose} />
      <div className="sheet" role="dialog" aria-modal="true" aria-label="Connect a phone">
        <div className="sheet-h">
          <h2>Connect a phone</h2>
          <button className="icon-btn" style={{ marginLeft: 'auto' }} onClick={onClose} aria-label="Close">
            <Icon name="x" />
          </button>
        </div>
        <div className="sheet-b">{body}</div>
      </div>
    </>
  )
}
