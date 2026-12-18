import { EditorContent, NodeViewWrapper, ReactNodeViewRenderer, useEditor, type Editor, type ReactNodeViewProps } from '@tiptap/react'
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { stopEditing, useEditing, type CaretAt } from '../editor/editing'
import { descriptionExtensions, MentionNode, MENTION_NODE } from '../editor/extensions'
import { isBareUrl } from '../editor/links'
import { inlineOnly } from '../editor/paste'
import { useTextAutosave } from '../editor/useTextAutosave'
import { saveText } from '../replica/actions'
import { useReplica } from '../replica/store'
import type { Issue, LogEvent } from '../replica/types'
import { useSession } from '../session'
import { mentionItems } from '../shell/issueMenus'
import { closeMenu, menuIsOpen, openMenu, setMenuQuery } from '../ui/menu'
import { Mention, useMember } from '../ui/people'
import { Rich } from '../ui/rich'
import { mentionAt } from './mentions'

const MARKDOWN = 'markdown'
/** Stands for an atom (a mention) in the text before the caret, so offsets stay the same. */
const ATOM = '\ufffc'

// ───────────────────────── the editor's pieces ─────────────────────────

/** `@{id}` shows the same chip as everywhere else. */
function MentionView({ node }: ReactNodeViewProps) {
  return (
    <NodeViewWrapper as="span" contentEditable={false}>
      <Mention id={String(node.attrs.id)} />
    </NodeViewWrapper>
  )
}
const ChipMention = MentionNode.extend({ addNodeView: () => ReactNodeViewRenderer(MentionView, { as: 'span' }) })

const markdownOf = (editor: Editor) => editor.getMarkdown().trim()
const setMarkdown = (editor: Editor, text: string) => editor.commands.setContent(text, { contentType: MARKDOWN, emitUpdate: false })
const focusAt = (editor: Editor, at: CaretAt) => editor.chain().focus(at, { scrollIntoView: false }).run()

/** The `@word` the caret is in, as the same shape the comment box uses. */
function mentionBeforeCaret(editor: Editor) {
  const { selection } = editor.state
  const { $from } = selection
  if (!selection.empty || $from.parent.type.spec.code) return null
  const before = $from.parent.textBetween(0, $from.parentOffset, undefined, ATOM)
  return mentionAt(before, before.length)
}

/** The mention menu follows the `@word` at the caret: it opens on `@`, filters as you type, closes when the word ends. */
function trackMention(editor: Editor) {
  const at = mentionBeforeCaret(editor)
  if (!at) {
    if (menuIsOpen('mention')) closeMenu()
    return
  }
  if (!menuIsOpen('mention')) {
    const caret = editor.view.coordsAtPos(editor.state.selection.from)
    const anchor = { getBoundingClientRect: () => new DOMRect(caret.left, caret.top, 0, caret.bottom - caret.top) } as Element
    openMenu(anchor, {
      sig: 'mention',
      kind: 'mention',
      title: 'Mention',
      items: mentionItems(useReplica.getState().view),
      selected: () => [],
      search: false,
      onPick: (id) => {
        const now = mentionBeforeCaret(editor)
        if (!now) return
        const to = editor.state.selection.from
        editor
          .chain()
          .focus()
          .insertContentAt({ from: to - now.query.length - 1, to }, [{ type: MENTION_NODE, attrs: { id } }, { type: 'text', text: ' ' }])
          .run()
      },
    })
  }
  setMenuQuery(at.query)
}

/** The last description edit by anyone else, newest first. */
const lastOtherEditor = (history: LogEvent[] | undefined, me: string) =>
  [...(history ?? [])].reverse().find((e) => e.actor !== me && (e.payload as { description?: unknown }).description)?.actor

type Theirs = { text: string; by: string | undefined }

// ───────────────────────────── the editor ─────────────────────────────

export default function DescriptionEdit({ issue }: { issue: Issue }) {
  const me = useSession((s) => s.member!.id)
  const stored = useRef(issue.description)
  stored.current = issue.description
  const focused = useRef(false)
  // True once something was typed since the editor got focus: then a change by someone else is a clash.
  const typed = useRef(false)
  // Every text this editor has put in the replica. The replica showing one of them back is not someone else's edit.
  const mine = useRef(new Set([issue.description]))
  // After a failed save the replica goes back to the old text, but what is on screen is what was typed.
  const failed = useRef(false)
  const [theirs, setTheirs] = useState<Theirs | null>(null)
  const [viewing, setViewing] = useState(false)
  const [done, setDone] = useState(false)
  const editorRef = useRef<Editor | null>(null)
  const save = useTextAutosave(issue.key, 'description', (f) => (failed.current = f))

  const extensions = useMemo(() => descriptionExtensions().map((x) => (x.name === MentionNode.name ? ChipMention : x)), [])
  const editor = useEditor({
    extensions,
    content: issue.description,
    contentType: MARKDOWN,
    editorProps: {
      attributes: { class: 'ed-prose', 'aria-label': 'Description', role: 'textbox', 'aria-multiline': 'true' },
      // Plain text that is Markdown becomes what it says. A paste from a web page carries HTML and goes the usual way,
      // and so does an address pasted over selected text: that makes the selection a link.
      handlePaste: (view, event) => {
        const text = event.clipboardData?.getData('text/plain')
        if (!text || event.clipboardData?.getData('text/html') || view.state.selection.$from.parent.type.spec.code) return false
        if (isBareUrl(text) && !view.state.selection.empty) return false
        const ed = editorRef.current
        if (!ed) return false
        const inline = inlineOnly(ed.markdown?.parse(text) ?? { type: 'doc' })
        return inline ? ed.commands.insertContent(inline) : ed.commands.insertContent(text, { contentType: MARKDOWN })
      },
      handleClick: (_view, _pos, event) => {
        const a = (event.target as Element).closest('a')
        if (a && (event.metaKey || event.ctrlKey)) window.open(a.href, '_blank', 'noreferrer noopener')
        return false
      },
    },
    onFocus: () => {
      focused.current = true
      typed.current = false
      mine.current = new Set([stored.current])
      setTheirs(null)
      setViewing(false)
      setDone(false)
    },
    onUpdate: ({ editor: ed }) => {
      typed.current = true
      const md = markdownOf(ed)
      mine.current.add(md)
      save.change(md)
      trackMention(ed)
    },
    onSelectionUpdate: ({ editor: ed }) => trackMention(ed),
    onBlur: () => {
      focused.current = false
      setDone(true)
      void save.flush()
    },
  })
  editorRef.current = editor

  useEffect(() => () => {
    if (menuIsOpen('mention')) closeMenu()
  }, [])

  // The replica moves: someone else wrote, or our own write came back.
  const history = useReplica((s) => s.view.history[issue.key])
  useEffect(() => {
    const ed = editorRef.current
    if (!ed) return
    const description = issue.description
    if (mine.current.has(description) || failed.current) return
    if (focused.current) {
      // Not while the person types: the editor keeps their text. If they typed, tell them on blur.
      if (typed.current) setTheirs({ text: description, by: lastOtherEditor(history, me) })
      else setMarkdown(ed, description)
      return
    }
    if (markdownOf(ed) !== description.trim()) setMarkdown(ed, description)
  }, [issue.description, history, me])

  const focus = useEditing((s) => s.field === 'description')
  const at = useEditing((s) => s.at)
  useEffect(() => {
    if (!focus || !editor) return
    stopEditing()
    focusAt(editor, at)
  }, [focus, at, editor])

  const takeTheirs = useCallback(() => {
    if (!theirs || !editor) return
    setMarkdown(editor, theirs.text)
    mine.current.add(theirs.text)
    void saveText(issue.key, 'description', theirs.text).catch(() => failed.current = true)
    setTheirs(null)
    setViewing(false)
  }, [theirs, editor, issue.key])

  return (
    <>
      <EditorContent editor={editor} className="desc ed-desc" />
      {theirs && done && <Clash theirs={theirs} viewing={viewing} onView={() => setViewing((v) => !v)} onUse={takeTheirs} />}
    </>
  )
}

function Clash({ theirs, viewing, onView, onUse }: { theirs: Theirs; viewing: boolean; onView: () => void; onUse: () => void }) {
  const who = useMember(theirs.by)
  return (
    <div className="ed-clash" role="status">
      <span>
        {who ? who.short : 'Someone'} also edited this.{' '}
        <button type="button" className="linkish" onClick={onView} aria-expanded={viewing}>
          {viewing ? 'Hide their version' : 'View their version'}
        </button>
      </span>
      {viewing && (
        <div className="ed-theirs">
          <div className="desc">{theirs.text ? <Rich text={theirs.text} /> : <p className="no-desc">Empty</p>}</div>
          <button type="button" className="linkish" onClick={onUse}>
            Use theirs
          </button>
        </div>
      )}
    </div>
  )
}
