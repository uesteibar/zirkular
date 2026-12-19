import type { IssueFile } from './types'

/** Where the server serves the bytes of a file. The name after the id is only for people: the id decides. */
const FILE_ROUTE = '/api/attachments'
/** The name segment the replica builds links with. It can never equal a sibling route; the download gets its real name from the server. */
const LINK_NAME = 'file'
const FILE_URL = /^\/api\/attachments\/(a_[0-9a-f]+)\/[^/?#\s]+$/

export const fileUrl = (id: string) => `${FILE_ROUTE}/${encodeURIComponent(id)}/${LINK_NAME}`

/** The address the server gives a file, ending in its own name so a saved copy keeps it. */
export const fileHref = (file: Pick<IssueFile, 'id' | 'name'>) => `${FILE_ROUTE}/${encodeURIComponent(file.id)}/${encodeURIComponent(file.name)}`

/** The file a Markdown address names, only when it is the server's own relative address for one. */
export function fileIdOfUrl(url: string): string | null {
  const m = FILE_URL.exec(url)
  if (!m || url.includes('..')) return null
  return m[1]!
}

export type MediaKind = 'image' | 'video'

/** What the server serves inline (and so what a page may show): raster pictures and video. Nothing else is shown, only linked. */
const IMAGE_TYPES = new Set(['image/png', 'image/jpeg', 'image/gif', 'image/webp', 'image/avif'])
const VIDEO_TYPES = new Set(['video/mp4', 'video/webm', 'video/quicktime'])
const IMAGE_EXTENSIONS = new Set(['png', 'jpg', 'jpeg', 'gif', 'webp', 'avif'])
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
