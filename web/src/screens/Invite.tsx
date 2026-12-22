import { useEffect, useState } from 'react'
import { useParams } from 'react-router'
import { api, ApiError } from '../api'
import { useSession } from '../session'
import { AccountForm, useLanding } from './AccountForm'
import { AuthFrame, Login } from './Login'

type Check = 'checking' | 'valid' | 'invalid'

const FALLBACK = 'Could not accept the invite'

/** `/invite/:code`: a person joins the invite's workspace, with a new account or with the one they have. */
export function Invite() {
  const { code = '' } = useParams()
  const signedIn = useSession((s) => s.status === 'signed-in')
  const [check, setCheck] = useState<Check>('checking')
  const [hasAccount, setHasAccount] = useState(false)
  const { landed, land } = useLanding()

  useEffect(() => {
    let live = true
    api
      .invite(code)
      .then((i) => live && setCheck(i.valid === false ? 'invalid' : 'valid'))
      .catch((e) => live && setCheck(e instanceof ApiError && e.status < 500 ? 'invalid' : 'valid'))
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
  if (signedIn) return <JoinAsMe onJoin={async () => land(await api.acceptInvite(code))} />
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
    <AuthFrame title="Join Zirkular">
      <AccountForm action="Join" busyAction="Joining…" fallback={FALLBACK} onSubmit={async (account) => land(await api.acceptInvite(code, account))} />
      <button className="btn lg" onClick={() => setHasAccount(true)}>
        I have an account
      </button>
    </AuthFrame>
  )
}

/** Whoever is signed in only says yes. */
function JoinAsMe({ onJoin }: { onJoin: () => Promise<void> }) {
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
    <AuthFrame title="Join a workspace">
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
