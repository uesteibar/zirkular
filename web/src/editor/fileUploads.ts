import type { Editor } from '@tiptap/core'
import { fileHref, fileIdOfUrl, mediaKind } from '../replica/files'
import type { IssueFile } from '../replica/types'
import { FILE_NODE, FILE_UPLOAD_NODE } from './extensions'

/** Uploads a file; `inline` says it will be shown in the text. Resolves to the file, or null after a toast. */
export type FileUploader = (file: File, inline: boolean) => Promise<IssueFile | null>

/** The files a paste or a drop carries. A paste with text in it is a paste of text, even when the clipboard also holds a picture of it. */
export function filesOf(data: DataTransfer | null, { textWins = false } = {}): File[] {
  if (!data || (textWins && data.getData('text/plain'))) return []
  return [...data.files]
}

let tokens = 0

/** The label of a file in text: brackets would end it early. */
export const altOf = (name: string) => name.replace(/[[\]\n\r]/g, ' ')

/** Where the placeholder stands now: the text around it moves while the file goes up. */
function placeOf(editor: Editor, token: string): number | null {
  let found: number | null = null
  editor.state.doc.descendants((node, pos) => {
    if (found !== null) return false
    if (node.type.name === FILE_UPLOAD_NODE && node.attrs.token === token) found = pos
    return found === null
  })
  return found
}

/** What an upload turned out to be, where it was waiting: the picture or video, or (it was no media after all) nothing. */
function settle(editor: Editor, token: string, file: IssueFile | null) {
  if (editor.isDestroyed) return
  const at = placeOf(editor, token)
  if (at === null) return
  const { state, view } = editor
  const node = file && mediaKind(file) ? state.schema.nodes[FILE_NODE]!.create({ src: fileHref(file), alt: altOf(file.name) }) : null
  view.dispatch(node ? state.tr.replaceWith(at, at + 1, node) : state.tr.delete(at, at + 1))
}

/**
 * Put files into the editor. A picture or video stands where the caret (or `at`) is, as a placeholder until it is up and
 * then as the file itself; any other file is uploaded and left to the list that shows files.
 */
export function uploadInto(editor: Editor, files: File[], upload: FileUploader, at?: number) {
  let place = at
  for (const file of files) {
    if (!mediaKind(file)) {
      void upload(file, false)
      continue
    }
    const token = `file-${++tokens}`
    const placeholder = { type: FILE_UPLOAD_NODE, attrs: { token, name: file.name } }
    const chain = editor.chain().focus()
    if (place === undefined) chain.insertContent(placeholder).run()
    else {
      chain.insertContentAt(place, placeholder).run()
      place = undefined
    }
    void upload(file, true).then((uploaded) => settle(editor, token, uploaded))
  }
}

/** Takes the pictures and videos of the files `ids` out of the text. The rest of it stays. */
export function takeOutFiles(editor: Editor, ids: ReadonlySet<string>) {
  const places: number[] = []
  editor.state.doc.descendants((node, pos) => {
    if (node.type.name === FILE_NODE && ids.has(fileIdOfUrl(String(node.attrs.src)) ?? '')) places.push(pos)
  })
  if (!places.length) return
  // From the end, so that taking one out does not move the next.
  const tr = places.reduceRight((t, at) => t.delete(at, at + 1), editor.state.tr)
  editor.view.dispatch(tr)
}
