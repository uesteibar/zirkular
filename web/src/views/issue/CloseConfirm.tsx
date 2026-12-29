import { useEffect } from 'react'
import { useReplica } from '../../replica/store'
import { useEscapeLayer } from '../../ui/useEscape'
import { confirmClose, count, dismissCloseAsk, installCloseGate, stayClause, useCloseAsk, type CloseAsk } from '../../replica/linkActions'

/** Mounted once, in the shell: takes over closing a parent and asks first. */
export function CloseHost() {
  useEffect(installCloseGate, [])
  const ask = useCloseAsk((s) => s.ask)
  return ask ? <CloseConfirm ask={ask} /> : null
}

/** The sentence of the confirm: what closes, and what an agent keeps open. */
function sentence(ask: CloseAsk) {
  const agents = [...new Set(ask.stay.map((s) => s.agent))].join(' and ')
  if (!ask.stay.length) {
    const n = ask.close.length
    return `${count(n)} ${n === 1 ? 'is' : 'are'} still open. ${n === 1 ? 'It' : 'They'} will close too.`
  }
  const n = ask.stay.length
  if (!ask.close.length) return `${count(ask.stay.length)} ${n === 1 ? 'is' : 'are'} still open, assigned to ${agents}. ${n === 1 ? 'It stays' : 'They stay'} open.`
  return `${ask.close.length} will close. ${stayClause(ask.stay)}.`
}

function CloseConfirm({ ask }: { ask: CloseAsk }) {
  const isTop = useEscapeLayer()
  const title = useReplica((s) => s.view.issues[ask.key]?.title ?? '')
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || !isTop()) return
      e.stopPropagation()
      dismissCloseAsk()
    }
    document.addEventListener('keydown', onKey, true)
    return () => document.removeEventListener('keydown', onKey, true)
  }, [isTop])
  const result = ask.status === 'canceled' ? 'Canceled' : 'Done'
  return (
    <>
      <div className="scrim" onClick={dismissCloseAsk} />
      <div className="modal modal-sm dialog-sheet" role="alertdialog" aria-modal="true" aria-label={`Mark ${ask.key} ${result}`}>
        <div className="confirm-body">
          <h3>
            Mark {ask.key} {result}?
          </h3>
          <p>
            <b>{title}</b> has open sub-issues. {sentence(ask)} You can undo it.
          </p>
        </div>
        <div className="modal-f">
          <span style={{ flex: 1 }} />
          <button className="btn" onClick={dismissCloseAsk}>
            Keep open
          </button>
          <button className="btn primary" autoFocus onClick={() => void confirmClose(ask)}>
            Mark {result} <kbd className="key-hint">↵</kbd>
          </button>
        </div>
      </div>
    </>
  )
}
