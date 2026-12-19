import { useEffect, useRef, useState } from 'react'
import { dismissWaitingAsk, useWaitingAsk, WAITING_QUESTION, type WaitingAsk } from '../../replica/waiting'
import { useReplica } from '../../replica/store'

/** Mounted once, in the shell: asks what an issue waits for before it moves into Waiting. */
export function WaitingHost() {
  const ask = useWaitingAsk((s) => s.ask)
  return ask ? <WaitingPrompt ask={ask} /> : null
}

function WaitingPrompt({ ask }: { ask: WaitingAsk }) {
  const title = useReplica((s) => s.view.issues[ask.key]?.title ?? '')
  const [note, setNote] = useState('')
  const field = useRef<HTMLInputElement>(null)
  const ready = note.trim().length > 0

  useEffect(() => {
    field.current?.focus({ preventScroll: true })
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.stopPropagation()
      dismissWaitingAsk()
    }
    document.addEventListener('keydown', onKey, true)
    return () => document.removeEventListener('keydown', onKey, true)
  }, [])

  const move = () => {
    if (!ready) return
    dismissWaitingAsk()
    void ask.send(note.trim())
  }

  return (
    <>
      <div className="scrim" onClick={dismissWaitingAsk} />
      <div className="modal modal-sm" role="dialog" aria-modal="true" aria-label={`Move ${ask.key} to Waiting`}>
        <div className="confirm-body">
          <h3>{WAITING_QUESTION}</h3>
          <p>
            <b>{ask.key}</b> {title}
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
            Move
          </button>
        </div>
      </div>
    </>
  )
}
