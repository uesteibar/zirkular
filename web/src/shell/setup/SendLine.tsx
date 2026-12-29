import { Icon } from '../../ui/icons'
import { showToast } from '../../ui/toast'
import { useCopied } from './CopyLine'

/** Shares by the phone's own sheet, text only. Closing the sheet sends nothing. */
async function share(text: string): Promise<boolean> {
  try {
    await navigator.share({ text })
    return true
  } catch (e) {
    if ((e as Error).name !== 'AbortError') showToast('Share failed', 'x')
    return false
  }
}

/** The line as it reads. Where its address has to break, the code goes down whole: at its hyphen it reads as two. */
function Shown({ line }: { line: string }) {
  const [before, address, code, after] = line.split(/(\S+\/start\/)(\S+)/)
  return (
    <>
      {before}
      {address}
      {code && <b>{code}</b>}
      {after}
    </>
  )
}

function CopyButton({ line, isMain, onCopy }: { line: string; isMain: boolean; onCopy: (ok: boolean) => void }) {
  const { copied, copy } = useCopied()
  return (
    <button className={'btn' + (isMain ? ' primary' : '')} disabled={!line} onClick={() => void copy(line).then(onCopy)}>
      <Icon name={copied ? 'check' : 'copy'} />
      {copied ? 'Copied' : 'Copy'}
    </button>
  )
}

/** A line for the agent with its two buttons: Share first, where the browser has it. */
export function SendLine({ line, onSent }: { line: string; onSent?: () => void }) {
  const shares = typeof navigator.share === 'function'
  const sent = (ok: boolean) => ok && onSent?.()
  return (
    <div className="su-send" aria-busy={!line}>
      <span>{line ? <Shown line={line} /> : 'Making your line…'}</span>
      <div>
        {shares && (
          <button className="btn primary" disabled={!line} onClick={() => void share(line).then(sent)}>
            <Icon name="share" />
            Share
          </button>
        )}
        <CopyButton line={line} isMain={!shares} onCopy={sent} />
      </div>
    </div>
  )
}
