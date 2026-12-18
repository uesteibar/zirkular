import { useRef } from 'react'
import { Icon } from '../ui/icons'
import { openMenu } from '../ui/menu'

export type MockTrigger = { id: string; label: string; run: () => void }

/** The small gray marker on a mocked surface. Its menu holds the variants to switch between. */
export function MockPill({ ticket, triggers = [], selected }: { ticket: string; triggers?: MockTrigger[]; /** The trigger that is on now, marked in the menu. */ selected?: string }) {
  const ref = useRef<HTMLButtonElement>(null)
  const open = () => {
    if (!ref.current) return
    openMenu(ref.current, {
      sig: `mock-${ticket}`,
      kind: 'pick',
      title: `Mock · ${ticket}`,
      search: false,
      items: triggers.map((t) => ({ id: t.id, label: t.label })),
      selected: () => (selected ? [selected] : []),
      onPick: (id) => triggers.find((t) => t.id === id)?.run(),
    })
  }
  return (
    <button ref={ref} type="button" className="mock-pill" onClick={open} aria-haspopup="dialog">
      Mock · {ticket}
      <Icon name="chevron-down" size="sm" />
    </button>
  )
}
