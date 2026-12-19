/** Turns a chosen file into the small square picture the server takes: a `data:` URI of at most 32 KB. */

/** The server's cap on a decoded picture (`src/avatar_image.rs`). */
export const MAX_IMAGE_BYTES = 32 * 1024
export const AVATAR_SIDE = 128
export const NOT_A_PICTURE = 'That file is not a picture. Choose a PNG, JPEG or WebP image.'
export const TOO_BIG = 'That picture cannot be made small enough. Try a simpler one.'

const WEBP = 'image/webp'
const PNG = 'image/png'
const SVG = 'image/svg+xml'
const WEBP_QUALITIES = [0.9, 0.8, 0.7, 0.6, 0.5, 0.4, 0.3, 0.2]
/** PNG has no quality: it gets smaller by having fewer pixels. */
const PNG_SIDE_FACTORS = [1, 0.875, 0.75, 0.625, 0.5]

/** A picture of `side` px square encoded as `type`; a browser that cannot do `type` answers with a PNG. */
export type Encoder = (type: typeof WEBP | typeof PNG, quality: number, side: number) => string

const mediaType = (uri: string) => uri.slice(5, uri.indexOf(';'))

export function decodedBytes(uri: string): number {
  const b64 = uri.slice(uri.indexOf(',') + 1)
  const padding = b64.endsWith('==') ? 2 : b64.endsWith('=') ? 1 : 0
  return (b64.length / 4) * 3 - padding
}

const fits = (uri: string) => decodedBytes(uri) <= MAX_IMAGE_BYTES

/** The best picture that fits: WebP at falling quality, or PNG at falling size where WebP is not available. `null` when none does. */
export function encodeUnderLimit(encode: Encoder, side: number): string | null {
  for (const quality of WEBP_QUALITIES) {
    const uri = encode(WEBP, quality, side)
    if (mediaType(uri) !== WEBP) break
    if (fits(uri)) return uri
  }
  for (const factor of PNG_SIDE_FACTORS) {
    const uri = encode(PNG, 1, Math.max(1, Math.round(side * factor)))
    if (fits(uri)) return uri
  }
  return null
}

type Source = { width: number; height: number; draw: CanvasImageSource; close: () => void }

async function decode(file: File): Promise<Source> {
  if (typeof createImageBitmap === 'function') {
    // The orientation in the file's metadata is applied, so a phone photo is not turned on its side.
    const bitmap = await createImageBitmap(file, { imageOrientation: 'from-image' })
    return { width: bitmap.width, height: bitmap.height, draw: bitmap, close: () => bitmap.close() }
  }
  const url = URL.createObjectURL(file)
  const img = new Image()
  img.src = url
  try {
    await img.decode()
  } catch (e) {
    URL.revokeObjectURL(url)
    throw e
  }
  return { width: img.naturalWidth, height: img.naturalHeight, draw: img, close: () => URL.revokeObjectURL(url) }
}

/** Thrown for a file the person can fix by choosing another; the message is for them. */
export class PictureError extends Error {}

/** The centred square of `file`, at most 128 px (never larger than the source), as a `data:` URI under the server's cap. */
export async function squareImage(file: File): Promise<string> {
  if (!file.type.startsWith('image/') || file.type === SVG) throw new PictureError(NOT_A_PICTURE)
  let source: Source
  try {
    source = await decode(file)
  } catch {
    throw new PictureError(NOT_A_PICTURE)
  }
  try {
    const short = Math.min(source.width, source.height)
    if (short < 1) throw new PictureError(NOT_A_PICTURE)
    const crop = { x: (source.width - short) / 2, y: (source.height - short) / 2, size: short }
    const canvas = document.createElement('canvas')
    const encode: Encoder = (type, quality, side) => {
      canvas.width = canvas.height = side
      const ctx = canvas.getContext('2d')!
      ctx.imageSmoothingQuality = 'high'
      ctx.drawImage(source.draw, crop.x, crop.y, crop.size, crop.size, 0, 0, side, side)
      return canvas.toDataURL(type, quality)
    }
    const uri = encodeUnderLimit(encode, Math.min(AVATAR_SIDE, short))
    if (!uri) throw new PictureError(TOO_BIG)
    return uri
  } finally {
    source.close()
  }
}
