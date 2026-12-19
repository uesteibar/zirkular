import { describe, expect, it } from 'vitest'
import { parseMarkdown } from '../ui/markdown'
import { fileIdOfUrl, fileMarkdown, fileUrl, formatSize, mediaKind, referencedFileIds } from './files'

describe('fileIdOfUrl', () => {
  it('knows the URLs the server gives a file, whatever name they end in', () => {
    expect(fileIdOfUrl('/api/attachments/a_ef1a8a4c6ae9/shot-one.png')).toBe('a_ef1a8a4c6ae9')
    expect(fileIdOfUrl('/api/attachments/a_ef1a8a4c6ae9/file')).toBe('a_ef1a8a4c6ae9')
  })

  it('knows nothing else: another host, another route, a path that climbs', () => {
    for (const url of [
      'https://evil.test/api/attachments/a_ef1a8a4c6ae9/x.png',
      '//evil.test/api/attachments/a_ef1a8a4c6ae9/x.png',
      '/api/attachments/att_ef1a8a4c6ae9/x.png',
      '/api/attachments/a_ef1a8a4c6ae9',
      '/api/attachments/a_ef1a8a4c6ae9/../../me',
      '/api/attachments/a_ef1a8a4c6ae9/x.png?x=1',
      'https://x.test/cat.png',
    ]) {
      expect(fileIdOfUrl(url)).toBeNull()
    }
  })

  it('reads back the URL the replica builds from an id', () => {
    expect(fileIdOfUrl(fileUrl('a_0123456789ab'))).toBe('a_0123456789ab')
  })
})

describe('mediaKind', () => {
  it('shows the types the server serves inline as pictures and video, by the type it decided', () => {
    expect(mediaKind({ type: 'image/png', name: 'a' })).toBe('image')
    expect(mediaKind({ type: 'video/mp4', name: 'a' })).toBe('video')
    expect(mediaKind({ type: 'application/pdf', name: 'a.pdf' })).toBeNull()
  })

  it('an SVG is a file to download, even named like a picture: the server never serves it inline', () => {
    expect(mediaKind({ type: 'application/octet-stream', name: 'logo.svg' })).toBeNull()
    expect(mediaKind({ type: 'image/svg+xml', name: 'logo.svg' })).toBeNull()
  })

  it('reads the kind of a file about to be uploaded from its browser type, then its extension', () => {
    expect(mediaKind({ type: '', name: 'clip.MOV' })).toBe('video')
    expect(mediaKind({ type: '', name: 'photo.jpeg' })).toBe('image')
  })
})

describe('formatSize', () => {
  it('writes bytes the short way', () => {
    expect(formatSize(0)).toBe('0 B')
    expect(formatSize(900)).toBe('900 B')
    expect(formatSize(1536)).toBe('1.5 KB')
    expect(formatSize(5 * 1024 * 1024)).toBe('5 MB')
    expect(formatSize(52_428_800)).toBe('50 MB')
  })
})

describe('fileMarkdown', () => {
  const file = (name: string, type: string) => ({ id: 'a_0123456789ab', name, type })

  it('shows a picture or a video in place, and offers anything else as a link', () => {
    expect(fileMarkdown(file('shot.png', 'image/png'))).toMatch(/^!\[shot\.png\]\(/)
    expect(fileMarkdown(file('clip.mp4', 'video/mp4'))).toMatch(/^!\[/)
    expect(fileMarkdown(file('spec.pdf', 'application/pdf'))).toMatch(/^\[spec\.pdf\]\(/)
  })

  it('reads back as that very file, whatever the name holds', () => {
    for (const name of ['shot (2).png', 'a]b[c.png', 'my shot ünï.png', '../../etc/passwd.png', '.hidden.png', 'x?y#z.png']) {
      const [p] = parseMarkdown(fileMarkdown(file(name, 'image/png')))
      expect(p).toMatchObject({ children: [{ t: 'file', id: 'a_0123456789ab' }] })
    }
  })
})

describe('referencedFileIds', () => {
  it('lists the files a text shows or links, once each, and nothing from other addresses', () => {
    const text = [
      '![a](/api/attachments/a_000000000001/a.png)',
      'and [b](/api/attachments/a_000000000002/b.pdf) and again ![a](/api/attachments/a_000000000001/a.png)',
      '![x](https://x.test/api/attachments/a_000000000003/x.png)',
    ].join('\n')
    expect([...referencedFileIds(text)].sort()).toEqual(['a_000000000001', 'a_000000000002'])
  })
})
