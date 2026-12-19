import { useEffect, useState, type FormEvent } from 'react'
import { useNavigate, useParams } from 'react-router'
import { api, ApiError } from '../api'
import { useSession } from '../session'
import { path } from '../shell/routes'
import { AuthFrame } from './Login'

type Check = 'checking' | 'valid' | 'invalid'

/** `/invite/:code`: a person picks a name and a password and is signed in. */
export function Invite() {
  const { code = '' } = useParams()
  const navigate = useNavigate()
  const [check, setCheck] = useState<Check>('checking')
  const [name, setName] = useState('')
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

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

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      const member = await api.acceptInvite(code, { name: name.trim(), email: email.trim(), password })
      useSession.getState().adopt(member)
      void navigate(path.decisions(), { replace: true })
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not accept the invite')
      setBusy(false)
    }
  }

  if (check === 'checking') return null
  if (check === 'invalid') {
    return (
      <AuthFrame title="This invite does not work">
        <p className="auth-error" role="alert" style={{ minHeight: 0 }}>
          It was used already or it expired. Ask for a new link.
        </p>
      </AuthFrame>
    )
  }
  return (
    <AuthFrame title="Join Zirkular">
      <form onSubmit={(e) => void submit(e)} style={{ display: 'contents' }}>
        <label className="field-l" htmlFor="name">
          Name
        </label>
        <input id="name" autoComplete="name" autoFocus required value={name} onChange={(e) => setName(e.target.value)} />
        <label className="field-l" htmlFor="email">
          Email
        </label>
        <input
          id="email"
          type="email"
          autoComplete="username"
          required
          value={email}
          onChange={(e) => setEmail(e.target.value)}
        />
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
          {busy ? 'Joining…' : 'Join'}
        </button>
      </form>
    </AuthFrame>
  )
}
