/** The text fields of the issue page, and putting someone back where they were typing. */
import type { Editor } from '@tiptap/react'

const PAGE = '.issue:not(.pane)'
const FIELDS = {
  title: `${PAGE} .issue-title textarea`,
  description: `${PAGE} .ed-desc [contenteditable="true"]`,
  comment: `${PAGE} .ed-comment [contenteditable="true"]`,
}
type Field = keyof typeof FIELDS
export type Spot = { field: Field; from: number; to: number }

const WAIT_MS = 50
const WAIT_TRIES = 40

/** A rich editor's element knows its editor. */
const editorOf = (el: Element) => (el as Element & { editor?: Editor }).editor

export function spotOf(el: Element | null): Spot | null {
  const field = (Object.keys(FIELDS) as Field[]).find((f) => el?.matches(FIELDS[f]))
  if (!el || !field) return null
  if (el instanceof HTMLTextAreaElement) return { field, from: el.selectionStart, to: el.selectionEnd }
  const selection = editorOf(el)?.state.selection
  return { field, from: selection?.from ?? 0, to: selection?.to ?? 0 }
}

/** Focus `el` where its caret or selection was: both kinds of field keep that themselves. */
export function giveBack(el: Element | null) {
  if (!(el instanceof HTMLElement) || !el.isConnected) return
  const editor = editorOf(el)
  // At once, not a frame later as the editor's `focus` command does it: what restores focus would be first.
  if (editor) editor.view.focus()
  else el.focus({ preventScroll: true })
}

/** Into a field that was drawn anew. */
function place(el: Element, { from, to }: Spot) {
  giveBack(el)
  if (el instanceof HTMLTextAreaElement) el.setSelectionRange(from, to)
  else {
    const editor = editorOf(el)
    const end = editor?.state.doc.content.size ?? 0
    editor?.commands.setTextSelection({ from: Math.min(from, end), to: Math.min(to, end) })
  }
}

let kept: { key: string; spot: Spot } | null = null

/** Where someone was on `key` when they asked to move it: a question may stand in between. */
export function keepSpot(key: string, el: Element | null) {
  const spot = spotOf(el)
  kept = spot && { key, spot }
}

/**
 * The page of `key` is about to be replaced by the same issue under its new key. Returns what puts the person
 * back, once the new field is there.
 */
export function carrySpot(key: string): () => void {
  const at = globalThis.document?.activeElement ?? null
  const spot = spotOf(at) ?? (kept?.key === key ? kept.spot : null)
  kept = null
  if (!spot) return () => {}
  const old = document.querySelector(FIELDS[spot.field])
  let tries = WAIT_TRIES
  const look = () => {
    const el = document.querySelector(FIELDS[spot.field])
    if (el && el !== old) place(el, spot)
    else if (--tries) setTimeout(look, WAIT_MS)
  }
  return () => void setTimeout(look, WAIT_MS)
}
