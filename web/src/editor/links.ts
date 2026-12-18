/** `[text](url)` as typed, ending at the caret. Only addresses the app's Markdown would link: the same rule as ui/markdown.ts. */
const TYPED_LINK = /\[([^[\]]+)\]\((\S+?)\)$/
const SAFE_HREF = /^(https?:\/\/|mailto:|\/)/i

export type TypedLink = { text: string; href: string; length: number }

export function typedLink(before: string): TypedLink | null {
  const m = TYPED_LINK.exec(before)
  if (!m || !SAFE_HREF.test(m[2]!)) return null
  return { text: m[1]!, href: m[2]!, length: m[0].length }
}

/** A pasted text that is one web address and nothing else. */
export const isBareUrl = (text: string) => /^https?:\/\/\S+$/i.test(text.trim())
