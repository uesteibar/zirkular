import { useEffect, useRef, useState } from 'react'
import { dismissWaitingAsk, useWaitingAsk, WAITING_QUESTION, type WaitingAsk } from '../../replica/waiting'
import { useReplica } from '../../replica/store'
import { useEscapeLayer } from '../../ui/useEscape'

/** Mounted once, in the shell: asks what an issue waits for before it moves, or is created, into Waiting. */
export function WaitingHost() {
  const ask = useWaitingAsk((s) => s.ask)
  return ask ? <WaitingPrompt ask={ask} /> : null
}

function WaitingPrompt({ ask }: { ask: WaitingAsk }) {
  const isTop = useEscapeLayer()
  const key = 'key' in ask ? ask.key : null
  const title = useReplica((s) => ('title' in ask ? ask.title : (s.view.issues[ask.key]?.title ?? '')))
  const [note, setNote] = useState('title' in ask ? (ask.note ?? '') : '')
  const field = useRef<HTMLInputElement>(null)
  const ready = note.trim().length > 0

  useEffect(() => {
    field.current?.focus({ preventScroll: true })
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || !isTop()) return
      e.stopPropagation()
      dismissWaitingAsk()
    }
    document.addEventListener('keydown', onKey, true)
    return () => document.removeEventListener('keydown', onKey, true)
  }, [isTop])

  const move = () => {
    if (!ready) return
    dismissWaitingAsk()
    void ask.send(note.trim())
  }

  return (
    <>
      <div className="scrim wait-scrim" onClick={dismissWaitingAsk} />
      <div className="modal modal-sm wait-modal" role="dialog" aria-modal="true" aria-label={key ? `Move ${key} to Waiting` : 'New issue in Waiting'}>
        <div className="confirm-body">
          <h3>{WAITING_QUESTION}</h3>
          <p>
            {key && <b>{key}</b>} {title}
          </p>
          <input
            ref={field}
            className="wait-in"
            value={note}
            maxLength={500}
            aria-label={WAITING_QUESTION}
            placeholder="The staging deploy, from ops"
            onChange={(e) => setNote(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !e.nativeEvent.isComposing) {
                e.preventDefault()
                move()
              }
            }}
          />
        </div>
        <div className="modal-f">
          <span style={{ flex: 1 }} />
          <button className="btn" onClick={dismissWaitingAsk}>
            Cancel
          </button>
          <button className="btn primary" disabled={!ready} onClick={move}>
            {key ? 'Move' : 'Create issue'}
          </button>
        </div>
      </div>
    </>
  )
}
