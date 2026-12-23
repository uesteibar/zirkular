import { useState, type FormEvent } from 'react'
import { useSession } from '../session'
import { ChangeServerButton } from '../shell/ChangeServerButton'
import { Mark } from '../ui/icons'

export function AuthFrame({ title, children }: { title: string; children: React.ReactNode }) {
  return (
    <main className="auth">
      <div className="auth-card">
        <div className="ws">
          <span className="mark">
            <Mark />
          </span>
          <span className="ws-name">Zirkular</span>
        </div>
        <h1>{title}</h1>
        {children}
        <ChangeServerButton />
      </div>
    </main>
  )
}

/** `children` go under the form: another way in. */
export function Login({ children }: { children?: React.ReactNode }) {
  const { busy, error, login } = useSession()
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const submit = (e: FormEvent) => {
    e.preventDefault()
    void login(email, password)
  }
  return (
    <AuthFrame title="Sign in">
      <form onSubmit={submit} style={{ display: 'contents' }}>
        <label className="field-l" htmlFor="email">
          Email
        </label>
        <input
          id="email"
          type="email"
          autoComplete="username"
          autoFocus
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
          autoComplete="current-password"
          required
          value={password}
          onChange={(e) => setPassword(e.target.value)}
        />
        <p className="auth-error" role="alert">
          {error}
        </p>
        <button className="btn primary lg" type="submit" disabled={busy}>
          {busy ? 'Signing in…' : 'Sign in'}
        </button>
      </form>
      {children}
    </AuthFrame>
  )
}
