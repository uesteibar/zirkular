import type { Editor } from '@tiptap/react'
import { useMemo, useRef, useState } from 'react'
import { dueMarks, type DueMarkKind } from '../editor/dueMark'
import { useDueMark, useDueText } from '../editor/useDueText'
import type { Due } from '../ui/dueDate'
import { accept, dueNow, edited, pickDue, refuse, type DueChoice, type FoundDue } from './newIssueDue'

/** What the description's editor needs to draw the words of a date, and to hear the click or the key that answers them. */
export function useDueWordMarks() {
  const answer = useRef<(kind: DueMarkKind) => void>(() => {})
  const [extensions] = useState(() => [dueMarks((kind) => answer.current(kind))])
  return { extensions, answer }
}

type Options = {
  editor: Editor | null
  /** From `useDueWordMarks`. */
  answer: ReturnType<typeof useDueWordMarks>['answer']
  title: string
  choice: DueChoice
  change: (to: (choice: DueChoice) => DueChoice) => void
  repeats: boolean
  /** The words are read again when the day changes: "tomorrow" is another day then. */
  today: string
}

/** The due date of the New issue dialog, from its words and from what was done about them. */
export function useNewIssueDue({ editor, answer, title, choice, change, repeats, today }: Options) {
  const described = useDueText(editor, (before, after) => change((c) => edited(c, before, after, new Date())))
  const text = useMemo(() => ({ title, description: described.text }), [title, described])
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const now = useMemo(() => dueNow(choice, text, new Date(), repeats), [choice, text, repeats, today])
  const { set, offer } = now
  const drawn = set ?? offer
  const beforeCaret = useDueMark(editor, described, drawn?.field === 'description' ? drawn : null, set ? 'set' : 'offer')

  const turnDown = (words: FoundDue | null) => words && change((c) => refuse(c, text[words.field].slice(words.from, words.to)))
  const onUndo = () => turnDown(set)
  const onRefuse = () => turnDown(offer)
  const onAccept = () => offer && change((c) => accept(c, offer, text))
  answer.current = (kind) => void (kind === 'set' ? onUndo() : onAccept())

  return { now, text, tabAccepts: beforeCaret === 'offer', onUndo, onRefuse, onAccept, onPick: (due: Due | null) => change((c) => pickDue(c, due)) }
}
