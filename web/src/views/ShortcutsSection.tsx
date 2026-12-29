import { useSession } from '../session'
import { Icon } from '../ui/icons'
import { usePhone, useUi } from '../ui/state'

/** On your own profile: the way to the keys of the app. Not on a phone, which has no keyboard. */
export function ShortcutsSection({ member }: { member: string }) {
  const me = useSession((s) => s.member!.id)
  const phone = usePhone()
  if (member !== me || phone) return null
  return (
    <div className="box">
      <div className="box-h">
        Keyboard shortcuts
        <button className="btn box-act" onClick={() => useUi.getState().setShortcuts(true)}>
          <Icon name="command" size="sm" />
          Show all
        </button>
      </div>
      <p className="shortcuts-note">Every key the app takes, and the keys of each page.</p>
    </div>
  )
}
