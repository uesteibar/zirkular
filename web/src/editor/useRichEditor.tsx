import type { AnyExtension, JSONContent, Node as TiptapNode } from '@tiptap/core'
import { EditorState } from '@tiptap/pm/state'
import { NodeViewWrapper, ReactNodeViewRenderer, useEditor, type Editor, type ReactNodeViewProps } from '@tiptap/react'
import { useEffect, useMemo, useRef, useState, type ComponentType } from 'react'
import { useReplica } from '../replica/store'
import { fileIdOfUrl } from '../replica/files'
import { FileMedia } from '../ui/file-media'
import { IssueRef } from '../ui/issue-ref'
import { Mention } from '../ui/people'
import { descriptionExtensions, FILE_NODE, FILE_UPLOAD_NODE, ISSUE_NODE, MENTION_NODE } from './extensions'
import { filesOf, uploadInto, type FileUploader } from './fileUploads'
import { keepSource } from './keepSource'
import { linkClicks, openLink } from './linkClicks'
import { isBareUrl } from './links'
import { inlineOnly } from './paste'
import { readMarkdown } from './readMarkdown'
import { inCell, textPlace } from './tableEditing'
import { closeTriggerMenu, trackTriggers } from './triggerMenu'
import { withoutEmptyEnd } from './writeMarkdown'

/** `@{id}` shows the same chip as everywhere else. */
function MentionView({ node }: ReactNodeViewProps) {
  return (
    <NodeViewWrapper as="span" contentEditable={false}>
      <Mention id={String(node.attrs.id)} />
    </NodeViewWrapper>
  )
}

/** An issue key shows the issue: status, key and title. */
function IssueView({ node }: ReactNodeViewProps) {
  return (
    <NodeViewWrapper as="span" contentEditable={false}>
      <IssueRef issueKey={String(node.attrs.key)} />
    </NodeViewWrapper>
  )
}

/** A picture or video of one of the issue's files, shown as it will read. */
function FileView({ node }: ReactNodeViewProps) {
  const id = fileIdOfUrl(String(node.attrs.src))
  return (
    <NodeViewWrapper as="span" contentEditable={false}>
      {id ? <FileMedia id={id} alt={String(node.attrs.alt)} /> : null}
    </NodeViewWrapper>
  )
}

/** The place a file will appear, while it goes up. */
function UploadView({ node }: ReactNodeViewProps) {
  return (
    <NodeViewWrapper as="span" contentEditable={false}>
      <span className="md-file uploading" role="status">
        Uploading {String(node.attrs.name)}…
      </span>
    </NodeViewWrapper>
  )
}

const NODE_VIEWS: Record<string, ComponentType<ReactNodeViewProps>> = {
  [MENTION_NODE]: MentionView,
  [ISSUE_NODE]: IssueView,
  [FILE_NODE]: FileView,
  [FILE_UPLOAD_NODE]: UploadView,
}

const issueExists = (key: string) => !!useReplica.getState().view.issues[key]
const read = (text: string) => readMarkdown(text, { knownIssue: issueExists })

/** The stored text each editor was given: what it saves is that text wherever nothing was changed. */
const sources = new WeakMap<Editor, string>()
const LEADING_BLANK_LINES = /^(?:[^\S\n]*\n)+/

/** The indent of a first line is part of the text, so only empty lines are taken off the start. */
const written = (editor: Editor, doc: JSONContent) =>
  keepSource(sources.get(editor) ?? '', doc, { knownIssue: issueExists })
    .replace(LEADING_BLANK_LINES, '')
    .trimEnd()

export const markdownOf = (editor: Editor) => written(editor, editor.getJSON())

/** `markdownOf` for a text that is sent for good, without the empty list item the caret may be on. */
export const sentMarkdown = (editor: Editor) => written(editor, withoutEmptyEnd(editor.getJSON()))

/**
 * `undoable: false`: the text comes from elsewhere and starts a new history, so ⌘Z neither takes it
 * back nor brings back what was there before.
 */
export const setMarkdown = (editor: Editor, text: string, { undoable = true }: { undoable?: boolean } = {}) => {
  sources.set(editor, text)
  const done = editor.commands.setContent(read(text), { emitUpdate: false })
  if (!undoable) {
    // A new state on the same document and plugins: the history plugin starts empty.
    const { doc, selection, plugins } = editor.state
    editor.view.updateState(EditorState.create({ doc, selection, plugins }))
  }
  return done
}

/** Puts `text` before what is in the editor. The caret stays where it was. */
export const prependMarkdown = (editor: Editor, text: string) => editor.commands.insertContentAt(0, read(text).content!, { updateSelection: false })

/** Puts `text` after what is in the editor, as blocks of its own. The caret stays where it was. */
export const appendMarkdown = (editor: Editor, text: string) =>
  editor.commands.insertContentAt(editor.state.doc.content.size, read(text).content!, { updateSelection: false })

export type RichEditorOptions = {
  content: string
  label: string
  placeholder?: string
  /** ⌘↵ or Ctrl+↵. */
  onSubmit?: () => void
  onFocus?: () => void
  onBlur?: () => void
  /** Called with the Markdown after every change made in the editor. */
  onChange?: (markdown: string, editor: Editor) => void
  /** Where pasted and dropped files go. Without it, files are left to the browser. */
  uploader?: FileUploader
  /** A plain click or tap on a link opens it. Without it, only ⌘/Ctrl+click does. Read once, when the editor is made. */
  followLinks?: boolean
  /** Extensions that only this box has. Read once, when the editor is made. */
  extensions?: AnyExtension[]
  /** `false`: typing `@` opens no menu of people and issues. Read once, when the editor is made. */
  mentions?: boolean
}

const NO_EXTENSIONS: AnyExtension[] = []

/** The one editor of the app: Markdown in, Markdown out, with `@` mentions of people and issues and a `/` menu. */
export function useRichEditor({ content, label, placeholder, onSubmit, onFocus, onBlur, onChange, uploader, followLinks, mentions = true, extensions: more = NO_EXTENSIONS }: RichEditorOptions) {
  const editorRef = useRef<Editor | null>(null)
  const latest = useRef({ onSubmit, onFocus, onBlur, onChange, uploader })
  latest.current = { onSubmit, onFocus, onBlur, onChange, uploader }

  const [own] = useState(more)
  const extensions = useMemo(
    () => [
      ...descriptionExtensions({ knownIssue: issueExists, placeholder }).map((x) => {
        const view = NODE_VIEWS[x.name]
        return view ? (x as TiptapNode).extend({ addNodeView: () => ReactNodeViewRenderer(view, { as: 'span' }) }) : x
      }),
      ...own,
    ],
    [placeholder, own],
  )

  const [initial] = useState(() => ({ text: content, doc: read(content) }))
  const [track] = useState(() => (ed: Editor) => trackTriggers(ed, { mentions }))
  // One set of handlers for the editor's life: they remember the press, and the page can render before the release.
  const [links] = useState(() =>
    followLinks ? { className: 'ed-prose ed-follow', handlers: linkClicks() } : { className: 'ed-prose', handlers: {} },
  )
  const editor = useEditor({
    extensions,
    content: initial.doc,
    onBeforeCreate: ({ editor: ed }) => void sources.set(ed, initial.text),
    editorProps: {
      attributes: { class: links.className, 'aria-label': label, role: 'textbox', 'aria-multiline': 'true' },
      // Plain text that is Markdown becomes what it says. A paste from a web page carries HTML and goes the usual way,
      // and so does an address pasted over selected text: that makes the selection a link.
      handleDOMEvents: links.handlers,
      handlePaste: (view, event) => {
        const files = latest.current.uploader ? filesOf(event.clipboardData, { textWins: true }) : []
        if (files.length && editorRef.current) {
          event.preventDefault()
          uploadInto(editorRef.current, files, latest.current.uploader!)
          return true
        }
        const text = event.clipboardData?.getData('text/plain')
        if (!text?.trim() || event.clipboardData?.getData('text/html') || view.state.selection.$from.parent.type.spec.code) return false
        // A cell takes it on one line.
        if (inCell(view.state.selection.$from)) return false
        if (isBareUrl(text) && !view.state.selection.empty) return false
        const ed = editorRef.current
        if (!ed) return false
        const doc = read(text)
        return ed.commands.insertContent(inlineOnly(doc) ?? doc.content!)
      },
      handleDrop: (view, event, _slice, moved) => {
        const files = !moved && latest.current.uploader ? filesOf(event.dataTransfer) : []
        if (!files.length || !editorRef.current) return false
        event.preventDefault()
        const at = view.posAtCoords({ left: event.clientX, top: event.clientY })?.pos
        uploadInto(editorRef.current, files, latest.current.uploader!, at === undefined ? at : textPlace(view.state.doc, at))
        return true
      },
      handleClick: (_view, _pos, event) => {
        const a = (event.target as Element).closest('a')
        if (a && (event.metaKey || event.ctrlKey)) openLink(a.href)
        return false
      },
      handleKeyDown: (_view, event) => {
        if (event.key !== 'Enter' || !(event.metaKey || event.ctrlKey) || !latest.current.onSubmit) return false
        event.preventDefault()
        latest.current.onSubmit()
        return true
      },
    },
    onFocus: () => latest.current.onFocus?.(),
    onUpdate: ({ editor: ed }) => {
      latest.current.onChange?.(markdownOf(ed), ed)
      track(ed)
    },
    onSelectionUpdate: ({ editor: ed }) => track(ed),
    onBlur: () => latest.current.onBlur?.(),
  })
  editorRef.current = editor

  useEffect(() => closeTriggerMenu, [])
  return editor
}
