import { useEffect, useRef, useState } from 'react'
import { api } from '../api'
import { copyText } from '../ui/clipboard'
import { Icon } from '../ui/icons'
import { useUi } from '../ui/state'
import { expiresIn } from '../ui/time'
import { showToast } from '../ui/toast'
import { useWorkspace } from './workspaces'

type Invite = { link: string; expires_at: number }

/** Invite links are made on the server; a relative one gets this page's origin. */
const absolute = (url: string) => (url.startsWith('/') ? window.location.origin + url : url)

export function InviteDialog() {
  const open = useUi((s) => s.invite)
  return open ? <Invite /> : null
}

/** A small dialog (a bottom sheet on a phone). It explains first; only its button creates the invite. */
function Invite() {
  const close = () => useUi.getState().setInvite(false)
  const [invite, setInvite] = useState<Invite | null>(null)
  const [problem, setProblem] = useState<string | null>(null)
  const [creating, setCreating] = useState(false)
  const open = useRef(true)
  const workspace = useWorkspace()?.name ?? ''

  useEffect(() => {
    open.current = true
    return () => {
      open.current = false
    }
  }, [])

  const create = () => {
    setCreating(true)
    setProblem(null)
    api
      .createInvite()
      .then((c) => open.current && setInvite({ link: absolute(c.url), expires_at: c.expires_at }))
      .catch((e) => open.current && setProblem(e instanceof Error ? e.message : 'Could not create the invite'))
      .finally(() => open.current && setCreating(false))
  }

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && close()
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [])

  const copy = async () => {
    if (!invite) return
    const ok = await copyText(invite.link)
    showToast(ok ? 'Invite link copied' : 'Copy failed', ok ? 'copy' : 'x')
  }

  return (
    <>
      <div className="scrim" onClick={close} />
      <div className="modal modal-sm dialog-sheet" role="dialog" aria-modal="true" aria-label={`Invite a human to ${workspace}`}>
        <div className="confirm-body">
          <h3>Invite a human to {workspace}</h3>
          <p>
            {invite
              ? 'Send this link to the person. It works once.'
              : 'Creates a link that lets one person join as a member. It works once and expires after a week.'}
          </p>
        </div>
        {invite && (
          <div className="codebox invite-box">
            <div style={{ minWidth: 0 }}>
              <div className="url">{invite.link}</div>
              <div className="sub">Expires {expiresIn(invite.expires_at)}</div>
            </div>
            <button className="btn" onClick={() => void copy()}>
              <Icon name="copy" size="sm" />
              Copy
            </button>
          </div>
        )}
        {problem && (
          <p className="invite-problem" role="alert">
            {problem}
          </p>
        )}
        <div className="modal-f">
          <span style={{ flex: 1 }} />
          {invite ? (
            <button className="btn primary" onClick={close}>
              Done
            </button>
          ) : (
            <>
              <button className="btn" onClick={close}>
                Cancel
              </button>
              <button className="btn primary" disabled={creating} onClick={create}>
                Create invite link
              </button>
            </>
          )}
        </div>
      </div>
    </>
  )
}
