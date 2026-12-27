import type { Editor } from '@tiptap/react'
import { useMemo, useRef, useState } from 'react'
import { dueMarks, type DueMark, type DueMarkKind } from '../editor/dueMark'
import { useDueMarks, useDueText } from '../editor/useDueText'
import type { Due } from '../ui/dueDate'
import type { DueField } from '../ui/dueWords/read'
import type { RepeatDraft } from '../ui/RepeatPicker'
import { dueEdited, dueNow, type DueChoice, type DueNow } from './newIssueDue'
import { chooseRepeat, holdsRepeat, repeatEdited, repeatNow, repeatShown, type RepeatChoice, type RepeatNow } from './newIssueRepeat'
import { accept, pick, refuse, sentTitle, type Found, type FromWords, type NewIssueText, type Place } from './newIssueWords'
import { useRuleRead } from './useRuleRead'

/** What the description's editor needs to draw the words, and to hear the click or the key that answers them. */
export function useWordMarks() {
  const answer = useRef<(mark: Pick<DueMark, 'of' | 'kind'>) => void>(() => {})
  const [extensions] = useState(() => [dueMarks((mark) => answer.current(mark))])
  return { extensions, answer }
}

type Choices = { dueChoice: DueChoice; repeatChoice: RepeatChoice }

/** The words of one of the two that are in a field, as they are drawn there. */
function drawn(field: DueField, of: DueMark['of'], { set, offer }: FromWords<Place>): DueMark[] {
  const words = set ?? offer
  const kind: DueMarkKind = set ? 'set' : 'offer'
  return words?.field === field ? [{ from: words.from, to: words.to, kind, of }] : []
}

const written = (text: NewIssueText, { field, from, to }: Place & { field: DueField }) => text[field].slice(from, to)

/** The repeat: its words say a rule, which is set or offered once the server has read it. */
function useNewIssueRepeat(choice: RepeatChoice, text: NewIssueText, held: boolean, today: string) {
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const wanted = useMemo(() => repeatNow(choice, text, new Date(), held), [choice, text, held, today])
  const words = wanted.set ?? wanted.offer
  const reading = useRuleRead(words && { rule: words.rule, field: words.field, words: written(text, words) }, today, text)
  const now = useMemo(() => repeatShown(choice, wanted, reading.read, text), [choice, wanted, reading.read, text])
  // What a create waits for and then sends is read from here: an answer can be in before the screen shows it.
  const latest = useRef({ choice, wanted, text, today })
  latest.current = { choice, wanted, text, today }
  const set = () => {
    const { wanted, text } = latest.current
    return wanted.set && { rule: wanted.set.rule, field: wanted.set.field, words: written(text, wanted.set) }
  }
  return {
    now,
    wantedSet: () => latest.current.wanted.set,
    current: (): RepeatNow => repeatShown(latest.current.choice, latest.current.wanted, reading.latest(), latest.current.text),
    /** Whether words are about to set a repeat that the server has not read yet. */
    unread: () => {
      const next = set()
      return !!next && (reading.latest()?.rule !== next.rule || reading.latest()?.field !== next.field)
    },
    read: () => reading.settle(set, latest.current.today),
  }
}

type Options = Choices & {
  editor: Editor | null
  /** From `useWordMarks`. */
  answer: ReturnType<typeof useWordMarks>['answer']
  title: string
  change: (to: (choices: Choices) => Partial<Choices>) => void
  /** Whether files or pictures wait for the issue. */
  attached: boolean
  /** The words are read again when the day changes: "tomorrow" is another day then. */
  today: string
}

/** The due date and the repeat of the New issue dialog, from its words and from what was done about them. */
export function useNewIssueWords({ editor, answer, title, dueChoice, repeatChoice, change, attached, today }: Options) {
  const described = useDueText(editor, (before, after) =>
    change((c) => ({
      dueChoice: dueEdited(c.dueChoice, before, after, new Date()),
      repeatChoice: repeatEdited(c.repeatChoice, 'description', before, after, new Date()),
    })),
  )
  const text = useMemo(() => ({ title, description: described.text }), [title, described])
  const repeat = useNewIssueRepeat(repeatChoice, text, holdsRepeat(dueChoice, attached), today)
  const repeats = !!repeat.now.repeat
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const due: DueNow = useMemo(() => dueNow(dueChoice, text, new Date(), repeats), [dueChoice, text, repeats, today])

  const marks = [...drawn('description', 'due', due), ...drawn('description', 'repeat', repeat.now)]
  const beforeCaret = useDueMarks(editor, described, marks)

  const latest = useRef({ title, due, text })
  latest.current = { title, due, text }
  /** What a create sends: words that set the date or the repeat leave the title. */
  const sending = () => {
    const { title, due } = latest.current
    const repeated = repeat.current()
    return { title: sentTitle(title, repeated.repeat ? repeated : due), due: due.due, repeat: repeated.repeat }
  }

  /** Changes what was done about one of the two, by the words of its `kind` on screen, when there are any. */
  const about = (of: DueMark['of'], kind: DueMarkKind, say: <C extends DueChoice | RepeatChoice>(choice: C, found: Found<Place>) => C) => {
    const found = (of === 'due' ? due : repeat.now)[kind]
    if (found) change((c) => (of === 'due' ? { dueChoice: say(c.dueChoice, found) } : { repeatChoice: say(c.repeatChoice, found) }))
  }
  /** Words were pressed, or the key right after them: set ones are undone, offered ones accepted. */
  const onWords = ({ of, kind }: Pick<DueMark, 'of' | 'kind'>) =>
    about(of, kind, (c, found) => (kind === 'set' ? refuse(c, written(text, found)) : accept(c, found, text)))
  answer.current = onWords

  const [titled] = [...drawn('title', 'due', due), ...drawn('title', 'repeat', repeat.now)]

  return {
    due,
    repeat: repeat.now,
    text,
    /** The words drawn in the title: of the date or of the repeat, never both. */
    titled: titled ?? null,
    /** Which offer Tab accepts right now. */
    tabAccepts: beforeCaret?.kind === 'offer' ? beforeCaret.of : null,
    onWords,
    /** The × of an offer. */
    onRefuse: (of: DueMark['of']) => about(of, 'offer', (c, found) => refuse(c, written(text, found))),
    sending,
    unread: repeat.unread,
    read: repeat.read,
    /** The title was edited: accepted words are followed through it. */
    onTitle: (before: string, after: string) => change((c) => ({ repeatChoice: repeatEdited(c.repeatChoice, 'title', before, after, new Date()) })),
    onDue: (picked: Due | null) => change((c) => ({ dueChoice: pick(c.dueChoice, picked) })),
    onRepeat: (picked: RepeatDraft | null) => change((c) => ({ repeatChoice: chooseRepeat(c.repeatChoice, repeat.wantedSet(), picked, latest.current.text) })),
  }
}
