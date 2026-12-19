import { describe, expect, it, vi } from 'vitest'
import { decodedBytes, encodeUnderLimit, MAX_IMAGE_BYTES, type Encoder } from './squareImage'

/** A data URI whose decoded size is `bytes`. */
const uri = (type: string, bytes: number) => `data:${type};base64,${btoa('x'.repeat(bytes))}`

describe('decodedBytes', () => {
  it('counts the bytes a data URI decodes to, padding included', () => {
    expect(decodedBytes(uri('image/png', 3))).toBe(3)
    expect(decodedBytes(uri('image/png', 4))).toBe(4)
    expect(decodedBytes(uri('image/png', 5))).toBe(5)
  })
})

describe('encodeUnderLimit', () => {
  it('keeps the first WebP that fits, at the highest quality', () => {
    const encode: Encoder = vi.fn((_type, _quality, _side) => uri('image/webp', 1000))
    expect(encodeUnderLimit(encode, 128)).toBe(uri('image/webp', 1000))
    expect(encode).toHaveBeenCalledTimes(1)
  })

  it('lowers the WebP quality in steps until the picture fits', () => {
    const sizes = new Map<number, number>()
    const encode: Encoder = (type, quality) => {
      sizes.set(quality, MAX_IMAGE_BYTES - 700 + Math.round(quality * 1000))
      return uri(type, sizes.get(quality)!)
    }
    const out = encodeUnderLimit(encode, 128)!
    expect(decodedBytes(out)).toBeLessThanOrEqual(MAX_IMAGE_BYTES)
    const tried = [...sizes.keys()]
    expect(tried).toEqual([...tried].sort((a, b) => b - a))
    expect(Math.min(...tried)).toBeLessThanOrEqual(0.7)
    expect(tried.length).toBeGreaterThan(1)
  })

  it('gives PNG when the browser cannot encode WebP, and shrinks it until it fits', () => {
    const calls: [string, number][] = []
    const encode: Encoder = (type, _quality, side) => {
      calls.push([type, side])
      // A browser without WebP answers with a PNG whatever it was asked for.
      return uri('image/png', side === 128 ? MAX_IMAGE_BYTES + 1 : 2000)
    }
    const out = encodeUnderLimit(encode, 128)!
    expect(out.startsWith('data:image/png')).toBe(true)
    expect(decodedBytes(out)).toBeLessThanOrEqual(MAX_IMAGE_BYTES)
    // Asked for WebP once, found it was not one, and did not keep lowering a quality that does nothing.
    expect(calls.filter(([type]) => type === 'image/webp')).toHaveLength(1)
    expect(Math.min(...calls.map(([, side]) => side))).toBeLessThan(128)
  })

  it('never goes above the side it was given', () => {
    const sides: number[] = []
    const encode: Encoder = (type, _q, side) => (sides.push(side), uri(type, MAX_IMAGE_BYTES + 1))
    encodeUnderLimit(encode, 50)
    expect(Math.max(...sides)).toBe(50)
  })

  it('says nothing fits when even the smallest does not', () => {
    expect(encodeUnderLimit((type) => uri(type, MAX_IMAGE_BYTES + 1), 128)).toBeNull()
  })
})
