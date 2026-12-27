import { useRef, useState, type KeyboardEvent, type MouseEvent, type RefObject } from 'react'
import { WORDS_HINT, type DueMark } from '../editor/dueMark'
import { useAutoGrow } from '../ui/autogrow'

/** Where the pointer is on the words themselves: past the end of the text a click only moves the caret. */
const isOn = (words: Element | null, { clientX: x, clientY: y }: MouseEvent) =>
  [...(words?.getClientRects() ?? [])].some((r) => x >= r.left && x <= r.right && y >= r.top && y <= r.bottom)

/** The key that answers words right after them, as in the description. */
const KEY_OF = { set: 'Backspace', offer: 'Tab' } as const

type Props = {
  field: RefObject<HTMLTextAreaElement | null>
  value: string
  words: DueMark | null
  onChange: (title: string) => void
  onWords: (words: DueMark) => void
}

/**
 * The title of a new issue, with the words that set its due date or its repeat in colour, or that only offer one. The colour is in a layer behind the field
 * that holds the same text, so the field is a textarea: it wraps, and an input would scroll sideways out of step with the
 * layer. It still takes no line break. The layer never touches the field, so it is also right while an IME composes.
 */
export function NewIssueTitle({ field, value, words, onChange, onWords }: Props) {
  const mark = useRef<HTMLElement>(null)
  const [over, setOver] = useState(false)
  useAutoGrow(field, value)

  const onKey = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.nativeEvent.isComposing || e.metaKey || e.ctrlKey || e.altKey) return
    if (e.key === 'Enter') return e.preventDefault()
    const { selectionStart, selectionEnd } = e.currentTarget
    if (e.shiftKey || !words || e.key !== KEY_OF[words.kind] || selectionStart !== words.to || selectionEnd !== words.to) return
    e.preventDefault()
    onWords(words)
  }
  const onClick = (e: MouseEvent<HTMLTextAreaElement>) => {
    if (words && e.currentTarget.selectionStart === e.currentTarget.selectionEnd && isOn(mark.current, e)) onWords(words)
  }
  const pointed = over && !!words
  return (
    <div className="ni-title-box">
      <div className="ni-title-back" aria-hidden="true">
        {words && (
          <>
            {value.slice(0, words.from)}
            <mark ref={mark} className={`due-words ${words.kind}`}>
              {value.slice(words.from, words.to)}
            </mark>
            {value.slice(words.to)}
          </>
        )}
      </div>
      <textarea
        className={'title-in' + (pointed ? ' on-words' : '')}
        id="ni-title"
        ref={field}
        rows={1}
        value={value}
        onChange={(e) => onChange(e.target.value.replace(/\n/g, ' '))}
        onKeyDown={onKey}
        onClick={onClick}
        onMouseMove={(e) => setOver(isOn(mark.current, e))}
        title={pointed ? WORDS_HINT[words.of][words.kind] : undefined}
        placeholder="Issue title"
        aria-label="Issue title"
        autoComplete="off"
      />
    </div>
  )
}
