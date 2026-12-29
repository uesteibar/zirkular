import { useEffect, useRef } from 'react'
import { useMenu, type MenuConfig } from '../ui/menu'
import { onMac } from './appWindow'
import { giveBack } from './fieldSpot'
import { chordAction, chordLabel, chordOf, showingKind, type ChordKind } from './propertyChords'

/** A modal, or a popover that takes its place. A menu is neither. */
const ON_TOP = '[aria-modal="true"], .pop, .epic-pop'

export type ChordHost = {
  inScope: boolean
  /** The modal the chords belong to, if any. */
  own: Element | null
  /** The `sig` of the menu that is this host's picker of `kind`. */
  sigOf: (kind: ChordKind) => string
  offered: (kind: ChordKind) => boolean
  /** Open the picker, with what a picker opened by chord adds to its menu. */
  open: (kind: ChordKind, extra: Pick<MenuConfig, 'shortcut' | 'onClose'>) => void
}

/** One key, for the page or dialog that `host` describes. */
function onChordKey(e: KeyboardEvent, host: (target: Element | null) => ChordHost) {
  const mac = onMac()
  const kind = chordOf(e, mac)
  if (!kind) return
  const at = e.target instanceof Element ? e.target : null
  const { inScope, own, sigOf, offered, open } = host(at)
  const menu = useMenu.getState().menu
  const showing = showingKind(menu?.sig, sigOf)
  const covered = [...document.querySelectorAll(ON_TOP)].some((el) => el !== own)
  const action = chordAction(kind, { inScope, covered, again: e.repeat || e.isComposing, showing, offered: offered(kind) })
  if (action === 'leave') return
  e.preventDefault()
  e.stopPropagation()
  if (action === 'hold') return
  // From one picker to the next, the way back stays the one of the first.
  const from = document.activeElement
  open(kind, { shortcut: chordLabel(kind, mac), onClose: showing ? menu!.onClose : () => giveBack(from) })
}

/**
 * The property chords of one page or dialog. They are read before the text field gets the key, so that ⌘E
 * makes no inline code where it opens the epics.
 */
export function useChordKeys(host: (target: Element | null) => ChordHost) {
  const now = useRef(host)
  now.current = host
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => onChordKey(e, now.current)
    document.addEventListener('keydown', onKey, true)
    return () => document.removeEventListener('keydown', onKey, true)
  }, [])
}
