import type { Editor } from '@tiptap/react'
import { useReplica } from '../replica/store'
import { ISSUE_ID_PREFIX, MENTION_MAX_ITEMS, mentionItems } from '../shell/issueMenus'
import { Icon } from '../ui/icons'
import { closeMenu, menuSig, openMenu, setMenuQuery, type MenuItem } from '../ui/menu'
import { ISSUE_NODE, MENTION_NODE } from './extensions'
import { inCell } from './tableEditing'
import { triggerAt, type Trigger } from './triggers'

/** Stands for an atom (a mention) in the text before the caret, so offsets stay the same. */
const ATOM = '\ufffc'
const SIG = { mention: 'mention', slash: 'slash' } as const
const OWN_SIGS: string[] = Object.values(SIG)

type SlashCommand = { id: string; label: string; icon: string; run: (chain: ReturnType<Editor['chain']>) => { run: () => boolean } }

const SLASH_COMMANDS: SlashCommand[] = [
  { id: 'heading', label: 'Heading', icon: 'heading-2', run: (c) => c.setNode('heading', { level: 2 }) },
  { id: 'checklist', label: 'Checklist', icon: 'list-checks', run: (c) => c.toggleTaskList() },
  { id: 'code', label: 'Code block', icon: 'code', run: (c) => c.setCodeBlock() },
  { id: 'quote', label: 'Quote', icon: 'quote', run: (c) => c.setBlockquote() },
  { id: 'divider', label: 'Divider', icon: 'minus', run: (c) => c.setHorizontalRule() },
]
const slashItems = (): MenuItem[] => SLASH_COMMANDS.map((c) => ({ id: c.id, label: c.label, lead: <Icon name={c.icon} size="sm" /> }))

function triggerBeforeCaret(editor: Editor): Trigger | null {
  const { selection } = editor.state
  const { $from } = selection
  if (!selection.empty || $from.parent.type.spec.code) return null
  const at = triggerAt($from.parent.textBetween(0, $from.parentOffset, undefined, ATOM))
  // What the `/` menu makes are blocks, and a cell holds none.
  return at?.kind === 'slash' && inCell($from) ? null : at
}

function pickMention(editor: Editor, id: string) {
  const now = triggerBeforeCaret(editor)
  if (now?.kind !== 'mention') return
  const to = editor.state.selection.from
  // People and projects share one mention node; the id prefix says which. Issues keep their own node and show the key.
  const node = id.startsWith(ISSUE_ID_PREFIX)
    ? { type: ISSUE_NODE, attrs: { key: id.slice(ISSUE_ID_PREFIX.length) } }
    : { type: MENTION_NODE, attrs: { id } }
  editor.chain().focus().insertContentAt({ from: to - now.length, to }, [node, { type: 'text', text: ' ' }]).run()
}

function pickSlash(editor: Editor, id: string) {
  const now = triggerBeforeCaret(editor)
  const command = SLASH_COMMANDS.find((c) => c.id === id)
  if (now?.kind !== 'slash' || !command) return
  const to = editor.state.selection.from
  command.run(editor.chain().focus().deleteRange({ from: to - now.length, to })).run()
}

function openFor(editor: Editor, kind: Trigger['kind']) {
  const caret = editor.view.coordsAtPos(editor.state.selection.from)
  const anchor = { getBoundingClientRect: () => new DOMRect(caret.left, caret.top, 0, caret.bottom - caret.top) } as Element
  const common = { sig: SIG[kind], kind: 'mention' as const, selected: () => [], search: false }
  if (kind === 'mention') {
    openMenu(anchor, {
      ...common,
      title: 'Mention',
      items: mentionItems(useReplica.getState().view),
      maxItems: MENTION_MAX_ITEMS,
      onPick: (id) => pickMention(editor, id),
    })
  } else {
    openMenu(anchor, { ...common, title: 'Insert', items: slashItems(), onPick: (id) => pickSlash(editor, id) })
  }
}

export const closeTriggerMenu = () => {
  const sig = menuSig()
  if (sig && OWN_SIGS.includes(sig)) closeMenu()
}

/** The `@` menu and the `/` menu follow the word at the caret: they open on the sign, filter as you type, close when the word ends. */
export function trackTriggers(editor: Editor) {
  const at = triggerBeforeCaret(editor)
  if (!at) return closeTriggerMenu()
  if (menuSig() !== SIG[at.kind]) {
    closeTriggerMenu()
    openFor(editor, at.kind)
  }
  setMenuQuery(at.query)
}
