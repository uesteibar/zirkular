import { useState } from 'react'
import type { TextField, Theirs } from '../editor/textField'
import { useMember } from '../ui/people'
import { Rich } from '../ui/rich'

/** The line under a field someone else changed while you typed in it. It waits until the caret has left. */
export function Clash({ field, plain }: { field: TextField; plain?: boolean }) {
  if (!field.theirs || field.focused) return null
  return <Line theirs={field.theirs} plain={plain} onUse={() => field.useTheirs()} />
}

/** `plain`: their text is a line, such as a title, not Markdown. */
function Line({ theirs, plain, onUse }: { theirs: Theirs; plain?: boolean; onUse: () => void }) {
  const [viewing, setViewing] = useState(false)
  const who = useMember(theirs.by)
  return (
    <div className="ed-clash" role="status">
      <span>
        {who ? who.short : 'Someone'} also edited this.{' '}
        <button type="button" className="linkish" onClick={() => setViewing((v) => !v)} aria-expanded={viewing}>
          {viewing ? 'Hide their version' : 'View their version'}
        </button>
      </span>
      {viewing && (
        <div className="ed-theirs">
          {plain ? <p className="ed-theirs-title">{theirs.text}</p> : <div className="desc">{theirs.text ? <Rich text={theirs.text} /> : <p className="no-desc">Empty</p>}</div>}
          <button type="button" className="linkish" onClick={onUse}>
            Use theirs
          </button>
        </div>
      )}
    </div>
  )
}
