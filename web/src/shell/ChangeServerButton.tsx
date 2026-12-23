import { CHANGE_SERVER_LABEL, changeServer, offersChangeServer, useAppWindow } from './appWindow'

/** For a page without the account menu: without this, a wrong server address could not be corrected. */
export function ChangeServerButton() {
  const os = useAppWindow((s) => s.os)
  if (!offersChangeServer(os)) return null
  return (
    <button type="button" className="auth-server" onClick={changeServer}>
      {CHANGE_SERVER_LABEL}
    </button>
  )
}
