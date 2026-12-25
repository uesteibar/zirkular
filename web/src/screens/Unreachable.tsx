import { AuthFrame } from './Login'

/** Nothing is kept here to show and the server does not answer. The app asks again by itself; the button asks now. */
export function Unreachable() {
  return (
    <AuthFrame title="Cannot reach the server">
      <p className="auth-text" role="status">
        Zirkular keeps trying and opens by itself.
      </p>
      <button className="btn primary lg" onClick={() => window.location.reload()}>
        Try again
      </button>
    </AuthFrame>
  )
}
