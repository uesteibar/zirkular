import { useEffect, useState } from 'react'
import { useShallow } from 'zustand/react/shallow'
import { api, type Workspace } from '../api'
import { clearCache } from '../replica/idb'
import { leftBehind, type LeftBehind } from '../replica/leftBehind'
import { useReplica } from '../replica/store'
import type { Project } from '../replica/types'
import { openMenu } from '../ui/menu'
import { isMobile, useUi } from '../ui/state'
import { showToast } from '../ui/toast'
import { goTo } from './navigator'
import { pathIn } from './routes'
import { transferTargets } from './transfer'
import { ConfirmDialog } from './WorkspaceDialogs'
import { WorkspaceChip } from './WorkspaceChip'
import { useWorkspaces } from './workspaces'

const TITLE = 'Transfer to'

export function targetsNow(): Workspace[] {
  const { list, open } = useWorkspaces.getState()
  return transferTargets(list, open)
}

/** Where to: the other workspaces I own. The pick asks before it moves anything. */
export function openTransferMenu(project: string, anchor: Element) {
  openMenu(anchor, {
    sig: 'transfer-' + project,
    kind: 'pick',
    title: TITLE,
    search: false,
    items: targetsNow().map((w) => ({ id: w.id, label: w.name, lead: <WorkspaceChip workspace={w} />, group: isMobile() ? undefined : TITLE })),
    selected: () => [],
    onPick: (to) => useUi.getState().setTransfer({ project, to }),
  })
}

export function TransferHost() {
  const transfer = useUi((s) => s.transfer)
  const project = useReplica((s) => (transfer ? s.view.projects[transfer.project] : undefined))
  const to = useWorkspaces((s) => s.list.find((w) => w.id === transfer?.to))
  return project && to ? <Transfer key={project.id + to.id} project={project} to={to} /> : null
}

/** What the move clears, in words. */
function losses({ assigned, requests }: LeftBehind, target: string): string[] {
  const lines = []
  if (assigned === 1) lines.push(`1 assigned issue is assigned to someone who is not in ${target}; it will be unassigned.`)
  if (assigned > 1) lines.push(`${assigned} assigned issues are assigned to people who are not in ${target}; they will be unassigned.`)
  if (requests === 1) lines.push('1 open request to someone who is not there will be withdrawn.')
  if (requests > 1) lines.push(`${requests} open requests to people who are not there will be withdrawn.`)
  return lines
}

function Transfer({ project, to }: { project: Project; to: Workspace }) {
  /** The members of the target, once the server said who they are. */
  const [there, setThere] = useState<string[] | null>(null)
  const [problem, setProblem] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const left = useReplica(useShallow((s) => leftBehind(s.view, project.id, there ?? [])))
  const issues = useReplica((s) => Object.values(s.view.issues).filter((i) => i.project_id === project.id).length)
  const close = () => useUi.getState().setTransfer(null)

  useEffect(() => {
    let live = true
    api
      .membersOf(to.slug)
      .then((all) => live && setThere(all.filter((m) => !m.revoked_at).map((m) => m.id)))
      .catch((e) => live && setProblem(e instanceof Error ? e.message : `Could not read who is in ${to.name}`))
    return () => {
      live = false
    }
  }, [to])

  const transfer = async () => {
    setBusy(true)
    setProblem(null)
    try {
      await api.transferProject(project.id, to.slug)
      // What this device kept of the target does not have the project: it opens from the server's answer.
      await clearCache(to.id)
      close()
      goTo(pathIn(to.slug).project(project.id))
      showToast(`${project.key} is in ${to.name} now`)
    } catch (e) {
      setProblem(e instanceof Error ? e.message : 'Could not transfer the project')
      setBusy(false)
    }
  }

  return (
    <ConfirmDialog
      title={`Transfer ${project.name} to ${to.name}?`}
      action="Transfer project"
      mild
      problem={problem}
      busy={busy || !there}
      onClose={close}
      onConfirm={() => void transfer()}
    >
      <p>
        <b>{project.key}</b> {issues > 0 && `and its ${issues} ${issues === 1 ? 'issue' : 'issues'} `}
        {issues > 0 ? 'go' : 'goes'} to {to.name}, where only its members see {issues > 0 ? 'them' : 'it'}.
      </p>
      {there && losses(left, to.name).map((line) => <p key={line}>{line}</p>)}
    </ConfirmDialog>
  )
}
