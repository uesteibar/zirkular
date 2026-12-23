/**
 * The picture a notification shows of who wrote: their avatar as the app draws it,
 * as a PNG. `marked` adds the Zirkular icon in the corner, for where the system
 * does not show it itself (design ZIR-251, option B; sizes from its `art.py`).
 */
import type { Member } from '../replica/types'
import { FALLBACK_GLYPH, GLYPHS } from '../ui/icons'

const CANVAS = 192
/** The avatar beside the icon, and the icon. */
const INSET = 176
const MARK = 76
const GAP = 8
const MARK_RADIUS = Math.round((MARK * 14) / 64)
/** An agent is a rounded square, a person a circle. */
const AGENT_RADIUS = 0.28
const GLYPH_SHARE = 0.66
const INITIALS_SHARE = 0.38
/** Keeps a dark shape apart from a dark card. */
const EDGE = 'rgba(255,255,255,0.353)'
const EDGE_WIDTH = 3
const INK = '#27272a'
const PERSON_GROUND = '#e6e6ea'
const PERSON_INK = '#3f3f46'
const PICTURE_GROUND = '#fff'
const FONT = '600 {px}px Geist, ui-sans-serif, system-ui, sans-serif'
/** Read when drawing: the mark is whatever the build ships. */
const MARK_ADDRESS = '/icons/icon-192.png'

/** Where a picture is drawn and what it is drawn from. */
export type Surface = {
  canvas: () => HTMLCanvasElement
  load: (src: string) => Promise<CanvasImageSource & { width: number; height: number }>
}

const DOM: Surface = {
  canvas: () => document.createElement('canvas'),
  load: async (src) => {
    const image = new Image()
    image.src = src
    await image.decode()
    return image
  },
}

function rounded(context: CanvasRenderingContext2D, x: number, y: number, size: number, radius: number) {
  context.beginPath()
  context.roundRect(x, y, size, size, radius)
}

function edge(context: CanvasRenderingContext2D, x: number, y: number, size: number, radius: number) {
  const half = EDGE_WIDTH / 2
  rounded(context, x + half, y + half, size - EDGE_WIDTH, Math.max(0, radius - half))
  context.strokeStyle = EDGE
  context.lineWidth = EDGE_WIDTH
  context.stroke()
}

const glyphAddress = (name: string) =>
  'data:image/svg+xml;charset=utf-8,' +
  encodeURIComponent(
    `<svg xmlns="http://www.w3.org/2000/svg" width="${CANVAS}" height="${CANVAS}" viewBox="0 0 20 20" color="#fff">${GLYPHS[name] ?? GLYPHS[FALLBACK_GLYPH]!}</svg>`,
  )

/** The avatar in a `size` square at the top left, cut to its shape. */
async function avatar(context: CanvasRenderingContext2D, member: Member, size: number, surface: Surface) {
  const agent = member.kind === 'agent'
  const radius = agent ? Math.round(size * AGENT_RADIUS) : size / 2
  const picture = member.avatar_image ? await surface.load(member.avatar_image).catch(() => null) : null
  const glyph = !picture && agent ? await surface.load(glyphAddress(member.avatar)) : null
  context.save()
  rounded(context, 0, 0, size, radius)
  context.clip()
  context.fillStyle = picture ? PICTURE_GROUND : agent ? INK : PERSON_GROUND
  context.fillRect(0, 0, size, size)
  if (picture) {
    // Covers the square from the middle, as `object-fit: cover` does in the app.
    const side = Math.min(picture.width, picture.height)
    context.drawImage(picture, (picture.width - side) / 2, (picture.height - side) / 2, side, side, 0, 0, size, size)
  } else if (glyph) {
    const side = size * GLYPH_SHARE
    context.drawImage(glyph, (size - side) / 2, (size - side) / 2, side, side)
    edge(context, 0, 0, size, radius)
  } else {
    context.fillStyle = PERSON_INK
    context.font = FONT.replace('{px}', String(Math.round(size * INITIALS_SHARE)))
    context.textAlign = 'center'
    context.textBaseline = 'middle'
    context.fillText(member.avatar, size / 2, size / 2)
  }
  context.restore()
}

/** The Zirkular icon over the bottom right corner, with a see-through ring so it reads on any card. */
async function mark(context: CanvasRenderingContext2D, surface: Surface) {
  const icon = await surface.load(MARK_ADDRESS)
  const at = CANVAS - MARK
  context.save()
  context.globalCompositeOperation = 'destination-out'
  context.fillStyle = '#000'
  rounded(context, at - GAP, at - GAP, MARK + 2 * GAP, MARK_RADIUS + GAP)
  context.fill()
  context.restore()
  context.save()
  rounded(context, at, at, MARK, MARK_RADIUS)
  context.clip()
  context.drawImage(icon, at, at, MARK, MARK)
  edge(context, at, at, MARK, MARK_RADIUS)
  context.restore()
}

/** A PNG `data:` URI. Throws when it cannot be made: the notification then shows without it. */
export async function drawMember(member: Member, marked: boolean, surface: Surface = DOM): Promise<string> {
  const canvas = surface.canvas()
  canvas.width = canvas.height = CANVAS
  const context = canvas.getContext('2d')
  if (!context) throw new Error('No canvas to draw on')
  await avatar(context, member, marked ? INSET : CANVAS, surface)
  if (marked) await mark(context, surface)
  return canvas.toDataURL('image/png')
}
