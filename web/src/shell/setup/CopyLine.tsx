import { useEffect, useState } from 'react'
import { copyLine } from './actions'

const COPIED_MS = 2_000
/** A line with an address needs the whole width, or the address breaks. */
const ADDRESS = '://'

/** Copies, and says for a moment that it did. */
export function useCopied() {
  const [copied, setCopied] = useState(false)
  useEffect(() => {
    if (!copied) return
    const timer = setTimeout(() => setCopied(false), COPIED_MS)
    return () => clearTimeout(timer)
  }, [copied])
  const copy = async (line: string) => {
    const ok = await copyLine(line)
    setCopied(ok)
    return ok
  }
  return { copied, copy }
}

/** A line for the agent's chat, with its button. */
export function CopyLine({ line }: { line: string }) {
  const { copied, copy } = useCopied()
  return (
    <div className={'su-line' + (line.includes(ADDRESS) ? ' long' : '')}>
      <span>{line}</span>
      <button className="su-copy" onClick={() => void copy(line)}>
        {copied ? 'Copied' : 'Copy'}
      </button>
    </div>
  )
}
