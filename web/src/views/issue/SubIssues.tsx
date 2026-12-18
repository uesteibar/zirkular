import { useEffect, useRef, useState } from 'react'
import { create } from 'zustand'
import { Link, useNavigate } from 'react-router'
import { addSubIssue, NEW_SUB_STATUS, unlinkIssues } from '../../replica/linkActions'
import { LINK, parentOf, progress, subIssues } from '../../replica/relations'
import { useReplica } from '../../replica/store'
import { path } from '../../shell/routes'
import { Icon, StatusIcon } from '../../ui/icons'
import { AvById } from '../../ui/people'
import { showToast } from '../../ui/toast'
import { MenuButton } from '../IssueRow'

/** Which issue page has its "new sub-issue" row open, so the palette can open it too. */
const useSubAdd = create<{ issue: string | null; set: (issue: string | null) => void }>((set) => ({ issue: null, set: (issue) => set({ issue }) }))

/** The palette's "Add sub-issue": opens the title row on the issue page, unless this is itself a sub-issue. */
export function startSubIssue(issueKey: string) {
  const parent = parentOf(useReplica.getState().view, issueKey)
  if (parent) return showToast(`${issueKey} is a sub-issue of ${parent}. Sub-issues go one level deep.`, 'x')
  useSubAdd.getState().set(issueKey)
}

/** The sub-issues under the description, with "+ Add sub-issues". A sub-issue has none: one level only. */
export function SubIssues({ issueKey }: { issueKey: string }) {
  const view = useReplica((s) => s.view)
  const adding = useSubAdd((s) => s.issue === issueKey)
  const setAdding = (on: boolean) => useSubAdd.getState().set(on ? issueKey : null)
  const [pending, setPending] = useState<string[]>([])
  if (parentOf(view, issueKey)) return null
  const keys = subIssues(view, issueKey).filter((k) => view.issues[k])
  const prog = progress(view, issueKey)

  const add = async (title: string) => {
    setPending((p) => [...p, title])
    await addSubIssue(issueKey, title)
    setPending((p) => {
      const i = p.indexOf(title)
      return i < 0 ? p : [...p.slice(0, i), ...p.slice(i + 1)]
    })
  }

  return (
    <section className="rl-subs" aria-label="Sub-issues">
      {(keys.length > 0 || pending.length > 0) && (
        <div className="rl-subs-h">
          <h2>Sub-issues</h2>
          {prog && (
            <>
              <span className="rl-progress">
                {prog.done} of {prog.total}
              </span>
              <span className="rl-bar" aria-hidden="true">
                <span style={{ width: `${(prog.done / prog.total) * 100}%` }} />
              </span>
            </>
          )}
        </div>
      )}
      <div className="rl-sub-list">
        {keys.map((k) => (
          <SubRow key={k} parentKey={issueKey} issueKey={k} />
        ))}
        {pending.map((t, i) => (
          <div className="rl-sub-row pending" key={`p${i}`}>
            <span />
            <StatusIcon status={NEW_SUB_STATUS} />
            <span className="rl-title">{t}</span>
          </div>
        ))}
        {adding && <NewSubRow onAdd={add} onClose={() => setAdding(false)} />}
      </div>
      {!adding && (
        <div className="rl-add-line">
          <button className="rl-add" onClick={() => setAdding(true)}>
            <Icon name="plus" size="sm" />
            Add sub-issues
          </button>
        </div>
      )}
    </section>
  )
}

function SubRow({ parentKey, issueKey }: { parentKey: string; issueKey: string }) {
  const navigate = useNavigate()
  const issue = useReplica((s) => s.view.issues[issueKey])
  if (!issue) return null
  return (
    <div
      className="rl-sub-row"
      data-key={issueKey}
      role="link"
      tabIndex={-1}
      onClick={(e) => {
        if (!(e.target as Element).closest('a,button')) void navigate(path.issue(issueKey))
      }}
    >
      <Link to={path.issue(issueKey)} className="rl-key">
        {issueKey}
      </Link>
      <MenuButton kind="status" issueKey={issueKey} className="rl-hit" title="Change status" label={`Status of ${issueKey}. Change`}>
        <StatusIcon status={issue.status} />
      </MenuButton>
      <Link to={path.issue(issueKey)} className="rl-title">
        {issue.title}
      </Link>
      <MenuButton kind="assignee" issueKey={issueKey} className="rl-hit av-hit" title="Change assignee" label={`Assignee of ${issueKey}. Change`}>
        <AvById id={issue.assignee_id} size="s16" />
      </MenuButton>
      <button
        className="rl-x"
        aria-label={`Remove ${issueKey} from ${parentKey}`}
        title="Remove from this issue"
        onClick={() => void unlinkIssues({ kind: LINK.parent, from: issueKey, to: parentKey })}
      >
        <Icon name="x" size="sm" />
      </button>
    </div>
  )
}

/** Title only. Enter adds it and opens the next row; Esc or leaving an empty row closes it. */
function NewSubRow({ onAdd, onClose }: { onAdd: (title: string) => void; onClose: () => void }) {
  const ref = useRef<HTMLInputElement>(null)
  const [title, setTitle] = useState('')
  useEffect(() => ref.current?.focus(), [])
  return (
    <div className="rl-sub-row new">
      <span />
      <StatusIcon status={NEW_SUB_STATUS} />
      <input
        ref={ref}
        value={title}
        placeholder="Sub-issue title"
        aria-label="Sub-issue title"
        onChange={(e) => setTitle(e.target.value)}
        onBlur={() => !title.trim() && onClose()}
        onKeyDown={(e) => {
          if (e.key === 'Escape') {
            e.preventDefault()
            e.stopPropagation()
            onClose()
          } else if (e.key === 'Enter' && !e.nativeEvent.isComposing) {
            e.preventDefault()
            const t = title.trim()
            if (!t) return onClose()
            setTitle('')
            onAdd(t)
          }
        }}
      />
    </div>
  )
}
