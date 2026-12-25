import { useRef, useState } from 'react'
import { create } from 'zustand'
import { isPersonal } from '../replica/personal'
import { setProjectIcon } from '../replica/actions'
import { useReplica } from '../replica/store'
import { Icon } from '../ui/icons'
import { Panel } from '../ui/popover'
import { DEFAULT_PROJECT_ICON, findProjectIcons, iconLabel } from '../ui/projectIcons'

type Open = { project: string; anchor: Element }
export const useIconPicker = create<{ open: Open | null }>(() => ({ open: null }))

/** Opens the icon picker of a shared project under `anchor` (a bottom sheet on a phone). A personal project keeps its lock. */
export function openIconPicker(project: string, anchor: Element) {
  if (isPersonal(useReplica.getState().view.projects[project])) return
  useIconPicker.setState({ open: { project, anchor } })
}

export const closeIconPicker = () => useIconPicker.setState({ open: null })

/** Mounted once, in the shell: whoever wants the picker calls `openIconPicker`. */
export function IconPickerHost() {
  const open = useIconPicker((s) => s.open)
  const anchor = useRef<Element | null>(null)
  anchor.current = open?.anchor ?? null
  if (!open) return null
  const close = closeIconPicker
  return (
    <Panel anchor={anchor} title="Project icon" className="icon-pop" onClose={close}>
      <IconPicker project={open.project} onDone={close} />
    </Panel>
  )
}

function IconPicker({ project: id, onDone }: { project: string; onDone: () => void }) {
  const current = useReplica((s) => s.view.projects[id]?.icon ?? DEFAULT_PROJECT_ICON)
  const [query, setQuery] = useState('')
  const found = findProjectIcons(query)
  const pick = (name: string) => {
    // The box is the default: choosing it puts the default back, so the project stores nothing.
    void setProjectIcon(id, name === DEFAULT_PROJECT_ICON ? '' : name)
    onDone()
  }
  return (
    <>
      <label className="icon-search">
        <Icon name="search" size="sm" />
        <input
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && found[0]) pick(found[0])
          }}
          placeholder="Search icons"
          aria-label="Search icons"
          autoComplete="off"
          spellCheck={false}
        />
      </label>
      <div className="icon-grid" role="listbox" aria-label="Icons">
        {found.map((name) => (
          <button
            key={name}
            className={'icon-cell' + (name === current ? ' sel' : '')}
            role="option"
            aria-selected={name === current}
            aria-label={iconLabel(name)}
            data-tip={iconLabel(name)}
            onClick={() => pick(name)}
          >
            <Icon name={name} />
          </button>
        ))}
        {!found.length && <div className="icon-empty">No icon matches “{query.trim()}”</div>}
      </div>
      <div className="icon-foot">
        <span>Everyone sees it</span>
        <button onClick={() => pick(DEFAULT_PROJECT_ICON)}>
          <Icon name="rotate-ccw" size="sm" />
          Default
        </button>
      </div>
    </>
  )
}

/** The icon of a project row as a button that opens the picker; a personal project shows its lock as it is. */
export function ProjectIconButton({ id, className, children }: { id: string; className?: string; children?: React.ReactNode }) {
  const personal = useReplica((s) => isPersonal(s.view.projects[id]))
  if (personal) return <span className={className}>{children}</span>
  return (
    <button className={className} aria-label="Change icon" aria-haspopup="dialog" data-tip="Change icon" onClick={(e) => openIconPicker(id, e.currentTarget)}>
      {children}
    </button>
  )
}
