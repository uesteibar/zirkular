import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it, vi } from 'vitest'
import { applyEvents } from '../replica/reducer'
import { EMPTY_REPLICA, type IssueFile, type LogEvent, type Replica } from '../replica/types'

const event = (seq: number, kind: string, issueKey: string | null, payload: object): LogEvent => ({ seq, at: seq, actor: 'u1', kind, issue_key: issueKey, payload })
const file = (id: string, name: string, type: string): IssueFile => ({ id, issue_key: 'SHR-1', name, size: 10, type, sha256: 'x', by: 'u1', at: 1 })

const view: Replica = applyEvents(EMPTY_REPLICA, [
  event(1, 'project.created', null, { id: 'p1', key: 'SHR', name: 'Shared' }),
  event(2, 'issue.created', 'SHR-1', { project_id: 'p1', number: 1, epic_id: null, title: 't', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V1' }),
  event(3, 'attachment.added', 'SHR-1', file('a_000000000001', 'shot.png', 'image/png')),
  event(4, 'attachment.added', 'SHR-1', file('a_000000000002', 'clip.mp4', 'video/mp4')),
  event(5, 'attachment.added', 'SHR-1', file('a_000000000003', 'logo.svg', 'application/octet-stream')),
])

vi.mock('../replica/store', () => ({ useReplica: (select: (s: { view: Replica }) => unknown) => select({ view }) }))

const { Rich } = await import('./rich')
const render = (text: string) => renderToStaticMarkup(<Rich text={text} />)

describe('a file of the issue in text', () => {
  it('shows a picture by its address, loaded when it comes into view, with its alt text', () => {
    const html = render('![the shot](/api/attachments/a_000000000001/shot.png)')
    expect(html).toContain('<img')
    expect(html).toContain('src="/api/attachments/a_000000000001/shot.png"')
    expect(html).toContain('loading="lazy"')
    expect(html).toContain('alt="the shot"')
  })

  it('plays a video in place on the phone too, with the native controls', () => {
    const html = render('![](/api/attachments/a_000000000002/clip.mp4)')
    expect(html).toContain('<video')
    expect(html).toContain('controls')
    expect(html).toContain('playsInline')
  })

  it('shows what the replica knows about the type, not what the text claims: an SVG is never drawn', () => {
    const html = render('![logo](/api/attachments/a_000000000003/logo.png)')
    expect(html).not.toContain('<img')
    expect(html).toContain('logo.svg')
  })

  it('says so when the file is gone, and draws nothing', () => {
    const html = render('![old](/api/attachments/a_00000000ffff/old.png)')
    expect(html).not.toContain('<img')
    expect(html).toContain('old')
  })
})
