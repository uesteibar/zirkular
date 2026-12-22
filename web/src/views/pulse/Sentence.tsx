import { createContext, useContext, useEffect, useId, useRef, useState } from 'react'
import { Link } from 'react-router'
import { useReplica } from '../../replica/store'
import { path } from '../../shell/routes'
import { Icon, StatusIcon } from '../../ui/icons'
import { capitalized, shownIssues, spoken, type Piece, type Spoken } from './pulse'

/** The words whose list of issues is open: which sentence, and which piece of it. One list is open at a time. */
export type Opened = { sentence: string; piece: number } | null

export const OpenedIssues = createContext<{ opened: Opened; toggle: (at: NonNullable<Opened>) => void }>({ opened: null, toggle: () => {} })

/** Words up to this long stay on one line. A longer title wraps like the text around it. */
const ONE_LINE = 25

const severalIn = (p: Piece | undefined): string[] | undefined => (p?.issues && p.issues.length > 1 ? p.issues : undefined)

/** Words that open what they are about: one issue by its page, several as a list. */
function IssueWords({ words, open, onToggle }: { words: Spoken; open: boolean; onToggle: () => void }) {
  if (severalIn(words)) {
    return (
      <span className="pu-nb">
        <button type="button" className="pu-link" aria-expanded={open} onClick={onToggle}>
          {words.text}
        </button>
        {words.tail}
      </span>
    )
  }
  return (
    <span className={words.text.length <= ONE_LINE ? 'pu-nb' : undefined}>
      <Link className="pu-link" to={path.issue(words.issues![0]!)}>
        {words.text}
      </Link>
      {words.tail}
    </span>
  )
}

/** One sentence of the page. `id` names it, so the page knows whose list is open. */
export function Sentence({ id, pieces, starts, selector }: { id: string; pieces: Piece[]; /** It starts a line of its own. */ starts?: boolean; selector?: (p: Spoken) => React.ReactNode }) {
  const { opened, toggle } = useContext(OpenedIssues)
  return spoken(pieces).map((p, i) => {
    if (p.slot) return selector?.(p)
    if (p.issues?.length) return <IssueWords key={i} words={p} open={opened?.sentence === id && opened.piece === i} onToggle={() => toggle({ sentence: id, piece: i })} />
    return <span key={i}>{starts && i === 0 ? capitalized(p.text) : p.text}</span>
  })
}

/** The words that are open in a sentence, when it is this one. */
export function openedIn(opened: Opened, id: string, pieces: Piece[]) {
  const words = opened?.sentence === id ? spoken(pieces)[opened.piece] : undefined
  const keys = severalIn(words)
  return keys && { title: capitalized(words!.text), keys }
}

/** The issues behind some words, one row each. One that this device does not know yet shows its key alone. */
function IssueRow({ issueKey, replace }: { issueKey: string; replace?: boolean }) {
  const issue = useReplica((s) => s.view.issues[issueKey])
  const project = useReplica((s) => (issue ? s.view.projects[issue.project_id]?.name : undefined))
  return (
    <Link className="pu-issue" to={path.issue(issueKey)} replace={replace}>
      {issue ? <StatusIcon status={issue.status} /> : <span className="st" />}
      <span className="pu-key">{issueKey}</span>
      <span className="pu-title">{issue?.title}</span>
      <span className="pu-of">{project}</span>
    </Link>
  )
}

export function InlineIssues({ keys }: { keys: string[] }) {
  const [all, setAll] = useState(false)
  const { shown, more } = shownIssues(keys, all)
  return (
    <div className="pu-issues">
      {shown.map((key) => (
        <IssueRow key={key} issueKey={key} />
      ))}
      {more > 0 && (
        <button type="button" className="pu-more" onClick={() => setAll(true)}>
          Show all {more}
        </button>
      )}
    </div>
  )
}

/** The same list on a phone. Opening an issue takes the place of the sheet in the history, so Back returns to the page. */
export function IssueSheet({ title, keys, onClose }: { title: string; keys: string[]; onClose: () => void }) {
  const heading = useId()
  const box = useRef<HTMLDivElement>(null)
  useEffect(() => box.current?.focus({ preventScroll: true }), [])
  return (
    <>
      <div className="scrim" onClick={onClose} />
      <div ref={box} className="sheet pu-sheet" role="dialog" aria-modal="true" aria-labelledby={heading} tabIndex={-1} onKeyDown={(e) => e.key === 'Escape' && onClose()}>
        <div className="sheet-h">
          <h2 id={heading}>{title}</h2>
          <button type="button" className="icon-btn" onClick={onClose} aria-label="Close">
            <Icon name="x" />
          </button>
        </div>
        <div className="sheet-b">
          {keys.map((key) => (
            <IssueRow key={key} issueKey={key} replace />
          ))}
        </div>
      </div>
    </>
  )
}
