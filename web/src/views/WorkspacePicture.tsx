import { useRef, useState } from 'react'
import { api, type Workspace } from '../api'
import { OWNER } from '../shell/roles'
import { WorkspaceChip } from '../shell/WorkspaceChip'
import { putWorkspace, useWorkspaces } from '../shell/workspaces'
import { showToast } from '../ui/toast'
import { squareImage } from './squareImage'

const LABEL = 'Picture'
const CHANGE = 'Change picture'

/** The workspace's picture in its settings. It saves as it is picked, apart from the name and address. */
export function WorkspacePicture({ workspace }: { workspace: Workspace }) {
  const input = useRef<HTMLInputElement>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  if (workspace.role !== OWNER) {
    return (
      <div className="nf-row ws-set ws-picture">
        <span>{LABEL}</span>
        <span className="ws-pic">
          <span className="ws-pick">
            <WorkspaceChip workspace={workspace} />
          </span>
        </span>
      </div>
    )
  }

  const run = async (work: () => Promise<void>) => {
    setBusy(true)
    setError(null)
    try {
      await work()
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not use that picture.')
    } finally {
      setBusy(false)
    }
  }

  const save = async (avatar_image: string | null) => {
    // The address may have changed since this was offered, and the Undo comes late.
    const slug = useWorkspaces.getState().list.find((w) => w.id === workspace.id)?.slug ?? workspace.slug
    putWorkspace((await api.updateWorkspace(slug, { avatar_image })).workspace)
  }

  const choose = (file: File | undefined) => {
    // The same file can be chosen again later.
    if (input.current) input.current.value = ''
    if (file) void run(async () => save(await squareImage(file)))
  }

  const remove = () =>
    void run(async () => {
      const before = workspace.avatar_image!
      await save(null)
      showToast('Picture removed', 'check', () => void run(() => save(before)))
    })

  const pick = () => input.current?.click()

  return (
    <>
      <div className="nf-row ws-set ws-picture">
        <span>{LABEL}</span>
        <span className="ws-pic">
          <button className="ws-pick" type="button" aria-label={CHANGE} disabled={busy} onClick={pick}>
            <WorkspaceChip workspace={workspace} />
          </button>
          <button className="btn" type="button" disabled={busy} onClick={pick}>
            {workspace.avatar_image ? CHANGE : 'Add picture'}
          </button>
          {workspace.avatar_image && (
            <button className="btn ghost" type="button" disabled={busy} onClick={remove}>
              Remove
            </button>
          )}
        </span>
      </div>
      <input ref={input} type="file" accept="image/*" hidden onChange={(e) => choose(e.target.files?.[0])} />
      {error && (
        <p className="pick-error ws-pick-error" role="alert">
          {error}
        </p>
      )}
    </>
  )
}
