import type { AgentRequest, App, DemoFrame, Pane } from '../../replica/types'
import { answerBlocks, ordered } from './blocks'

const GENERIC_SUBDOMAINS = new Set(['www', 'mail', 'app', 'docs', 'wiki'])

/** `name` when the agent gave one, else the domain's main label: `mail.google.com` reads "Google", `wiki.internal` "Wiki". */
export function appName(app: App): string {
  if (app.name) return app.name
  const labels = app.domain.split('.')
  const named = labels.length > 1 ? labels.slice(0, -1) : labels
  const main = named.find((l) => !GENERIC_SUBDOMAINS.has(l)) ?? named[0] ?? app.domain
  return main.charAt(0).toUpperCase() + main.slice(1)
}

export type Kind = { label: string; icon: string }

/** What the request asks for, in a word or two, from its first answer block. */
export function kindOf(r: AgentRequest): Kind {
  const b = answerBlocks(r)[0]
  switch (b?.type) {
    case 'draft':
      return b.format === 'email' ? { label: 'Approve email', icon: 'mail' } : { label: 'Approve draft', icon: 'file-text' }
    case 'approval':
      return { label: 'Approve', icon: 'thumbs-up' }
    case 'variants':
      return b.options.some((o) => o.demo) ? { label: 'Try and pick', icon: 'app-window' } : { label: 'Pick a design', icon: 'layout-grid' }
    case 'choice':
      return r.blocks.some((v) => v.type === 'compare') ? { label: 'Compare', icon: 'columns-2' } : { label: 'Choose', icon: 'list' }
    case 'multi':
      return { label: 'Pick several', icon: 'list-checks' }
    case 'number':
    case 'range':
      return { label: 'Set a value', icon: 'sliders-horizontal' }
    default:
      return { label: 'Answer', icon: 'message-square' }
  }
}

/** The key of an option's picture or demo. Its id alone is not enough: two questions of a request may both have a `1`. */
export const optionKey = (block: string, option: string) => `o:${block}:${option}`

/** Everything a request carries to look at. `key` is `v<block index>` or an `optionKey`. */
export type Media =
  /** `src` is the address of a picture that is not a request's own attachment, such as a file on an issue. */
  | { key: string; kind: 'image'; label: string; attachment: string; src?: string }
  | { key: string; kind: 'compare'; label: string; a: Pane; b: Pane }
  | { key: string; kind: 'demo'; label: string; attachment: string; frame: DemoFrame; option?: string }

export function mediaOf(r: AgentRequest): Media[] {
  const out: Media[] = []
  r.blocks.forEach((v, i) => {
    const key = `v${i}`
    if (v.type === 'image') out.push({ key, kind: 'image', label: v.caption ?? 'Image', attachment: v.attachment })
    if (v.type === 'compare') out.push({ key, kind: 'compare', label: `${v.a.label} and ${v.b.label}`, a: v.a, b: v.b })
    if (v.type === 'demo') out.push({ key, kind: 'demo', label: v.title ?? v.caption ?? 'Demo', attachment: v.attachment, frame: v.frame ?? 'desktop' })
  })
  // A design with a demo opens the demo: it is the thing to try. Its picture is the still on the card.
  // The designs page in the order of their cards, so the number on a card is its place here.
  for (const b of answerBlocks(r))
    if (b.type === 'variants')
      for (const o of ordered(b.options)) {
        const key = optionKey(b.id, o.id)
        if (o.demo) out.push({ key, kind: 'demo', label: o.label, attachment: o.demo, frame: o.frame ?? 'desktop', option: o.id })
        else if (o.image) out.push({ key, kind: 'image', label: o.label, attachment: o.image })
      }
  return out
}
