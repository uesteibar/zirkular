import { useRef } from 'react'
import type { MenuConfig } from '../ui/menu'
import { chordLabel, type ChordKind } from './propertyChords'
import { useChordKeys } from './useChordKeys'

const NAMES: Partial<Record<string, string>> = { status: 'Status', assignee: 'Assignee', labels: 'Labels', epic: 'Epic', project: 'Project' }

/** The tooltip of a chip of New issue: what it is, or what it holds, and its chord. */
export function chipTitle(kind: string, mac: boolean, holds?: string): string | undefined {
  const name = NAMES[kind]
  return name && `${holds || name} (${chordLabel(kind as ChordKind, mac)})`
}

/** The property chords of the New issue dialog, wherever the focus is in it. The ref goes on the dialog. */
export function useNewIssueChords(open: (kind: ChordKind, anchor: Element, extra: Partial<MenuConfig>) => void) {
  const modal = useRef<HTMLDivElement>(null)
  /** The last one: after the labels picked, the chip that adds another. None: a recurring draft has no status. */
  const chipOf = (kind: ChordKind) => [...(modal.current?.querySelectorAll(`[data-menu="ni-${kind}"]`) ?? [])].at(-1)
  useChordKeys(() => ({
    inScope: true,
    own: modal.current,
    sigOf: (kind) => `ni-${kind}`,
    offered: (kind) => !!chipOf(kind),
    open: (kind, extra) => open(kind, chipOf(kind)!, extra),
  }))
  return modal
}
