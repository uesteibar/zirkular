import type { JSONContent } from '@tiptap/core'

/** What a pasted Markdown document says when it is one paragraph: then it belongs inside the paragraph the caret is in, not after it. */
export function inlineOnly(doc: JSONContent): JSONContent[] | null {
  const [only, ...rest] = doc.content ?? []
  return !rest.length && only?.type === 'paragraph' && only.content ? only.content : null
}
