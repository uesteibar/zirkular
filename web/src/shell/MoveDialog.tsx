import { useEffect, useState, type ReactNode } from 'react'
import { api, type MoveOutcome } from '../api'
import { allowedAgents } from '../replica/agentAccess'
import { isPersonal } from '../replica/personal'
import { LINK } from '../replica/relations'
import { useReplica } from '../replica/store'
import type { LinkKind, Replica } from '../replica/types'
import { Icon } from '../ui/icons'
import { useUi } from '../ui/state'
import { moveFailure, moveNow } from './move'
import { ConfirmDialog } from './WorkspaceDialogs'

/** How a link reads from the issue that leaves: as its `from`, then as its `to`. */
const LINK_WORDS: Record<LinkKind, [string, string]> = {
  [LINK.blocks]: ['blocks', 'blocked by'],
  [LINK.relates]: ['related to', 'related to'],
  [LINK.duplicateOf]: ['duplicate of', 'duplicated by'],
  [LINK.parent]: ['sub-issue of', 'sub-issue'],
}

const LIST = new Intl.ListFormat('en', { type: 'conjunction' })
const listed = (items: string[]) => LIST.format(items)
const unique = <T,>(items: T[]) => [...new Set(items)]

type Fact = { icon: string; text: ReactNode }

function facts(view: Replica, preview: MoveOutcome, source: string, target: string): Fact[] {
  const { issues, removed } = preview
  const root = issues[0]?.from
  const from = view.projects[source]
  const to = view.projects[target]
  const moving = new Set(issues.map((i) => i.from))
  const name = (id: string) => <b>{view.members[id]?.name ?? id}</b>
  const out: Fact[] = []
  const first = issues[0]?.to
  const last = issues.at(-1)?.to
  if (issues.length > 1)
    out.push({
      icon: 'hash',
      text: (
        <>
          New keys <b>{`${first} ${issues.length === 2 ? 'and' : 'to'} ${last}`}</b>. Old keys stop working.
        </>
      ),
    })
  const epics = unique(removed.epics.map((e) => e.name))
  if (epics.length)
    out.push({
      icon: 'x',
      text: (
        <>
          Leaves the {epics.length === 1 ? 'epic' : 'epics'} <b>{listed(epics)}</b>
        </>
      ),
    })
  for (const l of removed.links) {
    const outgoing = moving.has(l.from)
    const mine = outgoing ? l.from : l.to
    out.push({
      icon: 'unlink',
      text: (
        <>
          Removes <b>{`${LINK_WORDS[l.kind][outgoing ? 0 : 1]} ${outgoing ? l.to : l.from}`}</b>
          {mine !== root && ` from ${mine}`}, which stays in {from?.name}
        </>
      ),
    })
  }
  for (const member of unique(removed.assignees.map((a) => a.member)))
    out.push({
      icon: 'user-round',
      text: (
        <>
          {name(member)} cannot use {to?.name} and is removed from {listed(removed.assignees.filter((a) => a.member === member).map((a) => a.key))}
        </>
      ),
    })
  for (const r of removed.requests)
    out.push({
      icon: 'inbox',
      text: (
        <>
          The request “{r.title}” to {name(r.to)} on {r.key} is withdrawn
        </>
      ),
    })
  if (isPersonal(to) && !allowedAgents(view, to).length)
    out.push({
      icon: 'eye',
      text: (
        <>
          <b>Only you</b> will see them.
        </>
      ),
    })
  return out
}

/** Everything a move of an issue with sub-issues takes and leaves, as the preview told it. `source` and `target`: project ids. */
export function MoveFacts({ view, preview, source, target }: { view: Replica; preview: MoveOutcome; source: string; target: string }) {
  const subs = preview.issues.slice(1)
  return (
    <ul className="move-facts">
      {subs.length > 0 && (
        <>
          <li>
            <Icon name="layers" size="sm" />
            <span>
              <b>{subs.length === 1 ? '1 sub-issue moves with it' : `${subs.length} sub-issues move with it`}</b>
            </span>
          </li>
          {subs.map((i) => (
            <li key={i.from} className="move-sub">
              {i.from} · {i.title}
            </li>
          ))}
        </>
      )}
      {facts(view, preview, source, target).map((fact, i) => (
        <li key={i}>
          <Icon name={fact.icon} size="sm" />
          <span>{fact.text}</span>
        </li>
      ))}
    </ul>
  )
}

export function MoveHost() {
  const moving = useUi((s) => s.moving)
  const source = useReplica((s) => (moving ? s.view.issues[moving.key]?.project_id : undefined))
  const target = useReplica((s) => (moving ? s.view.projects[moving.project]?.name : undefined))
  // The project the issue leaves, kept while the move takes the issue away.
  const [from, setFrom] = useState(source)
  if (source && source !== from) setFrom(source)
  return moving && from && target ? <Move key={moving.key + moving.project} issue={moving.key} source={from} target={moving.project} name={target} /> : null
}

function Move({ issue, source, target, name }: { issue: string; source: string; target: string; name: string }) {
  const [preview, setPreview] = useState<MoveOutcome | null>(null)
  const [problem, setProblem] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const view = useReplica((s) => s.view)
  const close = () => useUi.getState().setMoving(null)

  useEffect(() => {
    let live = true
    api
      .movePreview(issue, target)
      .then((read) => live && setPreview(read))
      .catch((e) => live && setProblem(moveFailure(e)))
    return () => {
      live = false
    }
  }, [issue, target])

  const move = async () => {
    setBusy(true)
    setProblem(null)
    try {
      await moveNow(issue, target)
      close()
    } catch (e) {
      setProblem(moveFailure(e))
      setBusy(false)
    }
  }

  return (
    <ConfirmDialog
      title={`Move ${issue} to ${name}?`}
      action={preview ? `Move ${preview.issues.length} issues` : 'Move issues'}
      mild
      problem={problem}
      busy={busy || !preview}
      onClose={close}
      onConfirm={() => void move()}
    >
      {preview && <MoveFacts view={view} preview={preview} source={source} target={target} />}
    </ConfirmDialog>
  )
}
