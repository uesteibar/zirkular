import { useEffect, useState } from 'react'
import { useParams } from 'react-router'
import { api, ApiError, isUnreachable, type InviteInfo, type NewAccount } from '../api'
import { useSession } from '../session'
import { AccountForm, useLanding } from './AccountForm'
import { AuthFrame, Login } from './Login'

type Check = 'checking' | 'valid' | 'invalid'
type Target = InviteInfo['workspace']

const FALLBACK = 'Could not accept the invite'
const joinTitle = (workspace: Target) => `Join ${workspace?.name ?? 'a workspace'}`

/** A look-up that failed. Only the server's own word makes an invite bad: else the form shows, and joining tells. */
export const checkAfter = (e: unknown): Check => (e instanceof ApiError && !isUnreachable(e) && e.status < 500 ? 'invalid' : 'valid')

/** `/invite/:code`: a person joins the invite's workspace, with a new account or with the one they have. */
export function Invite() {
  const { code = '' } = useParams()
  const [check, setCheck] = useState<Check>('checking')
  const [workspace, setWorkspace] = useState<Target>()
  const { landed, land } = useLanding()

  useEffect(() => {
    let live = true
    api
      .invite(code)
      .then((i) => {
        if (!live) return
        setWorkspace(i.workspace)
        setCheck(i.valid === false ? 'invalid' : 'valid')
      })
      .catch((e) => live && setCheck(checkAfter(e)))
    return () => {
      live = false
    }
  }, [code])

  if (check === 'checking' || landed) return null
  if (check === 'invalid') {
    return (
      <AuthFrame title="This invite does not work">
        <p className="auth-error" role="alert" style={{ minHeight: 0 }}>
          It was used already or it expired. Ask for a new link.
        </p>
      </AuthFrame>
    )
  }
  return <Join workspace={workspace} accept={async (account) => land(await api.acceptInvite(code, account))} />
}

/** Whoever is signed in joins as they are; anyone else makes an account or signs in first. */
export function Join({ workspace, accept }: { workspace: Target; accept: (account?: NewAccount) => Promise<void> }) {
  const signedIn = useSession((s) => s.status === 'signed-in')
  const [hasAccount, setHasAccount] = useState(false)
  if (signedIn) return <JoinAsMe title={joinTitle(workspace)} onJoin={() => accept()} />
  if (hasAccount) {
    return (
      <Login>
        <button className="btn lg" onClick={() => setHasAccount(false)}>
          Create a new account
        </button>
      </Login>
    )
  }
  return (
    <AuthFrame title={joinTitle(workspace)}>
      <AccountForm action="Join" busyAction="Joining…" fallback={FALLBACK} onSubmit={accept} />
      <button className="btn lg" onClick={() => setHasAccount(true)}>
        I have an account
      </button>
    </AuthFrame>
  )
}

/** Whoever is signed in only says yes. */
function JoinAsMe({ title, onJoin }: { title: string; onJoin: () => Promise<void> }) {
  const me = useSession((s) => s.member!)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const join = async () => {
    setBusy(true)
    setError(null)
    try {
      await onJoin()
    } catch (e) {
      setError(e instanceof Error ? e.message : FALLBACK)
      setBusy(false)
    }
  }
  return (
    <AuthFrame title={title}>
      <p className="auth-text">
        You are signed in as {me.name}
        {me.email && ` (${me.email})`}.
      </p>
      {error && (
        <p className="auth-error" role="alert">
          {error}
        </p>
      )}
      <button className="btn primary lg" disabled={busy} onClick={() => void join()}>
        {busy ? 'Joining…' : 'Join'}
      </button>
      <button className="btn lg" onClick={() => void useSession.getState().logout()}>
        Use another account
      </button>
    </AuthFrame>
  )
}
