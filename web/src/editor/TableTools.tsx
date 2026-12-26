import { useEditorState, type Editor } from '@tiptap/react'
import { useLayoutEffect, useRef } from 'react'
import { createPortal } from 'react-dom'
import { tableToolsPlace } from '../ui/place'
import { isMobile } from '../ui/state'
import { cellOf, columnRight, CURRENT_CELL_CLASS, deleteColumn, deleteRow, rowBelow } from './tableEditing'

const ACTIONS = [
  { label: 'Row below', run: rowBelow },
  { label: 'Column right', run: columnRight },
  { label: 'Delete row', run: deleteRow },
  { label: 'Delete column', run: deleteColumn },
]

/** The column an issue's text is in. The properties are beside it, and the tools must not cover them. */
const TEXT_COLUMN = '.issue-main'

type Edges = { left: number; right: number; top: number; bottom: number }

const both = (a: Edges, b: Edges): Edges => ({
  left: Math.max(a.left, b.left),
  right: Math.min(a.right, b.right),
  top: Math.max(a.top, b.top),
  bottom: Math.min(a.bottom, b.bottom),
})

/** The part of the window over the keyboard. */
function windowEdges(): Edges {
  const seen = window.visualViewport
  if (!seen) return { left: 0, right: window.innerWidth, top: 0, bottom: window.innerHeight }
  return { left: seen.offsetLeft, right: seen.offsetLeft + seen.width, top: seen.offsetTop, bottom: seen.offsetTop + seen.height }
}

/** The boxes around `el` that cut off what does not fit in them, from the inside out. */
function clipsOf(el: Element): Edges[] {
  const out: Edges[] = []
  for (let box = el.parentElement; box && box !== document.body; box = box.parentElement) {
    if (getComputedStyle(box).overflowY !== 'visible') out.push(box.getBoundingClientRect())
  }
  return out
}

function put(tools: HTMLElement, editor: Editor) {
  const cell = editor.view.dom.querySelector(`.${CURRENT_CELL_CLASS}`)
  const box = cell?.closest('.md-table')
  if (!cell || !box) return
  const clips = clipsOf(box)
  const table = both(box.getBoundingClientRect(), cell.closest('table')!.getBoundingClientRect())
  const seen = clips.reduce(both, both(table, windowEdges()))
  tools.hidden = seen.top >= seen.bottom
  if (tools.hidden) return
  const sizeAs = (across: boolean) => {
    tools.toggleAttribute('data-across', across)
    return { width: tools.offsetWidth, height: tools.offsetHeight }
  }
  const room = [clips.at(-1), box.closest(TEXT_COLUMN)?.getBoundingClientRect()]
  const view = room.reduce<Edges>((all, edges) => (edges ? both(all, edges) : all), windowEdges())
  const at = tableToolsPlace(
    { table, cell: cell.getBoundingClientRect(), view },
    { beside: isMobile() ? null : sizeAs(false), above: sizeAs(true) },
  )
  tools.toggleAttribute('data-across', at.across)
  tools.style.left = `${at.left}px`
  tools.style.top = `${at.top}px`
}

/** What can be done with the row and the column of the caret, beside the table while the caret is in it. */
export function TableTools({ editor }: { editor: Editor | null }) {
  const tools = useRef<HTMLDivElement>(null)
  const allowed = useEditorState({
    editor,
    selector: ({ editor: ed }) => (ed?.isFocused && cellOf(ed.state) ? ACTIONS.map(({ run }) => run(ed.state)) : null),
  })
  const shown = !!allowed

  useLayoutEffect(() => {
    if (!shown || !editor) return
    const place = () => void (tools.current && put(tools.current, editor))
    place()
    editor.on('transaction', place)
    window.addEventListener('scroll', place, { capture: true, passive: true })
    window.addEventListener('resize', place)
    window.visualViewport?.addEventListener('resize', place)
    window.visualViewport?.addEventListener('scroll', place)
    return () => {
      editor.off('transaction', place)
      window.removeEventListener('scroll', place, { capture: true })
      window.removeEventListener('resize', place)
      window.visualViewport?.removeEventListener('resize', place)
      window.visualViewport?.removeEventListener('scroll', place)
    }
  }, [shown, editor])

  if (!allowed || !editor) return null
  return createPortal(
    // A press leaves the focus, and so the caret, in the cell.
    <div ref={tools} className="tbl-tools" role="toolbar" aria-label="Table" onMouseDown={(e) => e.preventDefault()}>
      {ACTIONS.map(({ label, run }, i) => (
        <button key={label} type="button" tabIndex={-1} disabled={!allowed[i]} onClick={() => run(editor.state, editor.view.dispatch)}>
          {label}
        </button>
      ))}
    </div>,
    document.body,
  )
}
