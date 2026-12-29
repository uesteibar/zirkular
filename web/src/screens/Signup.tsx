import { useEffect, useState } from 'react'
import { Link, Navigate } from 'react-router'
import { api } from '../api'
import { useSession } from '../session'
import { outside } from '../shell/routes'
import { isMobile } from '../ui/state'
import { AccountForm, useLanding } from './AccountForm'
import { AuthFrame, Login } from './Login'

/** Whether this server lets anyone make an account; null until it answers. */
export function useSignupOpen(): boolean | null {
  const [open, setOpen] = useState<boolean | null>(null)
  useEffect(() => {
    let live = true
    api
      .signupOpen()
      .then((yes) => live && setOpen(yes))
      .catch(() => live && setOpen(false))
    return () => {
      live = false
    }
  }, [])
  return open
}

/** `/signup`: a new person, with a workspace of their own. */
export function Signup() {
  const signedIn = useSession((s) => s.status === 'signed-in')
  const open = useSignupOpen()
  const { landed, land } = useLanding()
  if (landed || open === null) return null
  if (signedIn) return <Navigate to="/" replace />
  if (!open) {
    return (
      <AuthFrame title="Sign-up is closed">
        <p className="auth-text">Ask someone in a workspace for an invite link.</p>
        <Link className="btn primary lg" to="/">
          Sign in
        </Link>
      </AuthFrame>
    )
  }
  return (
    <AuthFrame title="Create an account">
      <AccountForm action="Create account" busyAction="Creating…" fallback="Could not create the account" onSubmit={async (account) => land(await api.signUp(account), isMobile() ? 'decisions' : 'projects')} />
      <Link className="btn lg" to="/">
        I have an account
      </Link>
    </AuthFrame>
  )
}

/** The sign-in page, with a way to a new account where the server allows it. */
export function SignIn() {
  const open = useSignupOpen()
  return (
    <Login>
      {open && (
        <Link className="btn lg" to={outside.signup}>
          Create an account
        </Link>
      )}
    </Login>
  )
}
