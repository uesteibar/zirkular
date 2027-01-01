import type { IssueFile } from './types'

/** Where the server serves the bytes of a file. The name after the id is only for people: the id decides. */
const FILE_ROUTE = '/api/files'
/** The name segment the replica builds links with. It can never equal a sibling route; the download gets its real name from the server. */
const LINK_NAME = 'file'
const FILE_URL = /^\/api\/files\/(a_[0-9a-f]+)\/[^/?#\s]+$/

export const fileUrl = (id: string) => `${FILE_ROUTE}/${encodeURIComponent(id)}/${LINK_NAME}`

/** The address the server gives a file, ending in its own name so a saved copy keeps it. */
export const fileHref = (file: Pick<IssueFile, 'id' | 'name'>) =>
  `${FILE_ROUTE}/${encodeURIComponent(file.id)}/${encodeURIComponent(file.name).replace(/[()]/g, (c) => (c === '(' ? '%28' : '%29'))}`

/**
 * Version of the raw video page opened by the play tile. Browsers hold a year-old sandboxed copy
 * of the page under the plain address; bump the number only if a header change must ever reach
 * cached pages again.
 */
const VIDEO_PAGE_VERSION = 2

/** The address the play tile opens a video at, with a version query so a cached old page is not reused. */
export const videoPageHref = (file: Pick<IssueFile, 'id' | 'name'>) => `${fileHref(file)}?v=${VIDEO_PAGE_VERSION}`

/** The file a Markdown address names, only when it is the server's own relative address for one. */
export function fileIdOfUrl(url: string): string | null {
  const m = FILE_URL.exec(url)
  return m ? m[1]! : null
}

export type MediaKind = 'image' | 'video'

/**
 * What the server serves inline (and so what a page may show): raster pictures and video. Nothing else is shown, only linked.
 * HEIC is here for a file still on this device: the server makes a JPEG of it, and never answers with a HEIC type.
 */
const IMAGE_TYPES = new Set(['image/png', 'image/jpeg', 'image/gif', 'image/webp', 'image/avif', 'image/heic', 'image/heif'])
const VIDEO_TYPES = new Set(['video/mp4', 'video/webm', 'video/quicktime'])
const IMAGE_EXTENSIONS = new Set(['png', 'jpg', 'jpeg', 'gif', 'webp', 'avif', 'heic', 'heif', 'hif'])
const VIDEO_EXTENSIONS = new Set(['mp4', 'webm', 'mov'])

/**
 * A picture or a video, by the type the server decided from the bytes. A file still on this device
 * has no such type: the browser's, and then the extension, say what to expect.
 */
export function mediaKind(file: Pick<IssueFile, 'type' | 'name'>): MediaKind | null {
  if (IMAGE_TYPES.has(file.type)) return 'image'
  if (VIDEO_TYPES.has(file.type)) return 'video'
  if (file.type) return null
  const extension = file.name.split('.').pop()?.toLowerCase() ?? ''
  if (IMAGE_EXTENSIONS.has(extension)) return 'image'
  if (VIDEO_EXTENSIONS.has(extension)) return 'video'
  return null
}

const SIZE_UNITS = ['B', 'KB', 'MB', 'GB']
const KILO = 1024
const ROUND_ABOVE = 10

/**
 * Whether the text decides if an upload is wanted: it was to show there (`inline`), and what came back can. A HEIC the
 * server could not convert is a plain file, which the text never took.
 */
export const heldByText = (inline: boolean, uploaded: Pick<IssueFile, 'type' | 'name'>) => inline && mediaKind(uploaded) !== null

export function formatSize(bytes: number): string {
  let value = bytes
  let unit = 0
  while (value >= KILO && unit < SIZE_UNITS.length - 1) {
    value /= KILO
    unit++
  }
  const text = value >= ROUND_ABOVE || unit === 0 ? String(Math.round(value)) : String(Math.round(value * 10) / 10)
  return `${text} ${SIZE_UNITS[unit]}`
}

/** What goes in a description or comment to show or offer the file: a picture or video in place, anything else as a link. */
export function fileMarkdown(file: Pick<IssueFile, 'id' | 'name' | 'type'>): string {
  const label = file.name.replace(/[[\]\n\r]/g, ' ')
  return `${mediaKind(file) ? '!' : ''}[${label}](${fileHref(file)})`
}

/** The files an issue shows in its list: its own, but not those held in a comment still being written. Oldest first. */
export function visibleFiles(files: Record<string, IssueFile>, issueKey: string, held: Record<string, true>): IssueFile[] {
  return Object.values(files)
    .filter((f) => f.issue_key === issueKey && (f.comment_id || !held[f.id]))
    .sort((a, b) => a.at - b.at || a.id.localeCompare(b.id))
}

const REFERENCE = /\]\((\/api\/files\/a_[0-9a-f]+\/[^/?#\s)]+)\)/g

/** The files a text points at, as a picture or a link: what a comment already shows by itself. */
export function referencedFileIds(text: string): Set<string> {
  const ids = new Set<string>()
  for (const m of text.matchAll(REFERENCE)) {
    const id = fileIdOfUrl(m[1]!)
    if (id) ids.add(id)
  }
  return ids
}

/**
 * Which of the files a new-issue dialog holds go with the issue. A picture is wanted while the text still shows it;
 * a file attached on its own is wanted until it is taken out. Everything else is to be deleted.
 */
export function sortPending(mine: { id: string; inline: boolean }[], text: string): { link: string[]; discard: string[] } {
  const shown = referencedFileIds(text)
  const wanted = (f: { id: string; inline: boolean }) => !f.inline || shown.has(f.id)
  return { link: mine.filter(wanted).map((f) => f.id), discard: mine.filter((f) => !wanted(f)).map((f) => f.id) }
}
