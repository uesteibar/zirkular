import { useEffect, useRef } from 'react'
import { inDesktopApp } from '../push/desktop'
import { useUi } from '../ui/state'
import { useEscapeLayer } from '../ui/useEscape'
import { onMac } from './appWindow'
import { isFinderChord } from './keyBindings'
import { shortcutGroups, THEN } from './shortcutsList'
import '../styles/shortcuts.css'

function Keys({ keys }: { keys: string[] }) {
  return (
    <span className="shortcut-keys">
      {keys.map((key, i) => (key === THEN ? <span key={i}>then</span> : <kbd key={i}>{key}</kbd>))}
    </span>
  )
}

/** Read-only: the keys of the app, grouped. It lies over the page, and no key reaches what is behind it. */
export function ShortcutsDialog() {
  const close = () => useUi.getState().setShortcuts(false)
  const isTop = useEscapeLayer()
  const sheet = useRef<HTMLDivElement>(null)

  useEffect(() => {
    sheet.current?.focus()
    // Window capture runs before the listeners of the page, on the window and the document alike.
    const onKey = (e: KeyboardEvent) => {
      // Tab stays for the layers, which keep it inside the dialog.
      if (!isTop() || e.key === 'Tab') return
      // The chord for the palette leaves the dialog: the palette would open behind it.
      if (isFinderChord(e)) return close()
      e.stopImmediatePropagation()
      if (e.key !== 'Escape') return
      e.preventDefault()
      close()
    }
    window.addEventListener('keydown', onKey, true)
    return () => window.removeEventListener('keydown', onKey, true)
  }, [isTop])

  const groups = shortcutGroups({ mac: onMac(), desktop: inDesktopApp() })
  return (
    <>
      <div className="scrim" onClick={close} />
      <div ref={sheet} className="modal shortcuts" role="dialog" aria-modal="true" aria-label="Keyboard shortcuts" tabIndex={-1}>
        <div className="shortcuts-head">
          <h2>Keyboard shortcuts</h2>
          <button className="shortcuts-esc" onClick={close} aria-label="Close">
            esc
          </button>
        </div>
        <div className="shortcuts-body">
          {groups.map((group) => (
            <section key={group.title} className="shortcut-group">
              <h3>{group.title}</h3>
              <ul>
                {group.rows.map((row) => (
                  <li key={row.label}>
                    <span>{row.label}</span>
                    <Keys keys={row.keys} />
                  </li>
                ))}
              </ul>
            </section>
          ))}
        </div>
      </div>
    </>
  )
}
