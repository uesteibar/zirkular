import { useState, type FormEvent } from 'react'
import { useNavigate } from 'react-router'
import { isUnreachable, SERVER_UNREACHABLE, type Landed } from '../api'
import { useSession } from '../session'
import { pathIn } from '../shell/routes'
import { settleSignOut } from '../signOutMark'

/** Signs in whoever the server just let in, and opens the workspace it says. `landed` keeps the page still until then. */
export function useLanding() {
  const navigate = useNavigate()
  const [landed, setLanded] = useState(false)
  const land = (me: Landed, page: 'decisions' | 'projects' = 'decisions') => {
    const to = pathIn(me.workspace)
    setLanded(true)
    useSession.getState().adopt(me)
    void navigate(page === 'projects' ? to.projects : to.decisions(), { replace: true })
  }
  return { landed, land }
}

type AccountFormProps = {
  action: string
  busyAction: string
  /** What to say when the server gives no reason. */
  fallback: string
  onSubmit: (account: { name: string; email: string; password: string }) => Promise<void>
}

/** Name, email and password of a new person. */
export function AccountForm({ action, busyAction, fallback, onSubmit }: AccountFormProps) {
  const [name, setName] = useState('')
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      await settleSignOut()
      await onSubmit({ name: name.trim(), email: email.trim(), password })
    } catch (err) {
      setError(isUnreachable(err) ? SERVER_UNREACHABLE : err instanceof Error ? err.message : fallback)
      setBusy(false)
    }
  }

  return (
    <form onSubmit={(e) => void submit(e)} style={{ display: 'contents' }}>
      <label className="field-l" htmlFor="name">
        Name
      </label>
      <input id="name" autoComplete="name" autoFocus required value={name} onChange={(e) => setName(e.target.value)} />
      <label className="field-l" htmlFor="email">
        Email
      </label>
      <input id="email" type="email" autoComplete="username" required value={email} onChange={(e) => setEmail(e.target.value)} />
      <label className="field-l" htmlFor="password">
        Password
      </label>
      <input
        id="password"
        type="password"
        autoComplete="new-password"
        required
        minLength={8}
        value={password}
        onChange={(e) => setPassword(e.target.value)}
      />
      <p className="auth-error" role="alert">
        {error}
      </p>
      <button className="btn primary lg" type="submit" disabled={busy}>
        {busy ? busyAction : action}
      </button>
    </form>
  )
}
