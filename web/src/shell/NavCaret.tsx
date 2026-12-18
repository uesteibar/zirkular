import { Chevron } from '../ui/icons'

/** A project row's fold, right after its name, and only when the project has epics to fold. */
export function NavCaret({ open, onToggle }: { open: boolean; onToggle: () => void }) {
  return (
    <span
      className="nav-caret"
      onClick={(e) => {
        e.preventDefault()
        e.stopPropagation()
        onToggle()
      }}
    >
      <Chevron open={open} small />
    </span>
  )
}
