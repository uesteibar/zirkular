import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import type { Member, Project } from '../replica/types'

const members: Record<string, Member> = {}
const projects: Record<string, Project> = {}
vi.mock('../replica/store', () => ({
  useReplica: (select: (s: { view: { members: Record<string, Member>; projects: Record<string, Project> } }) => unknown) =>
    select({ view: { members, projects } }),
}))

const { Av, imageToShow, Mention } = await import('./people')

const IMAGE = 'data:image/png;base64,iVBORw0KGgo='
const agent = (extra: Partial<Member> = {}): Member => ({
  id: 'a1',
  kind: 'agent',
  name: 'Forge',
  short: 'Forge',
  avatar: 'star',
  email: null,
  role: null,
  created_at: 1,
  revoked_at: null,
  ...extra,
})

const render = (member: Member, size?: 's16' | 's28' | 's40' | 's72') =>
  renderToStaticMarkup(
    <MemoryRouter>
      <Av member={member} size={size} />
    </MemoryRouter>,
  )

describe('Av', () => {
  it.each(['s16', 's28', 's40', 's72'] as const)('shows the image of an agent that has one at %s, with an empty alt', (size) => {
    const html = render(agent({ avatar_image: IMAGE }), size)
    expect(html).toContain(`<img src="${IMAGE}"`)
    expect(html).toContain('alt=""')
    expect(html).toContain(`av agent ${size} has-img`)
    expect(html).not.toContain('<svg')
  })

  it('shows the glyph of an agent without an image, or with a cached record from before the field', () => {
    for (const m of [agent(), agent({ avatar_image: null })]) {
      const html = render(m)
      expect(html).toContain('<svg')
      expect(html).not.toContain('has-img')
      expect(html).not.toContain('<img')
    }
  })

  it('shows initials for a person', () => {
    const html = render(agent({ kind: 'human', avatar: 'AN' }))
    expect(html).toContain('AN')
    expect(html).not.toContain('<img')
  })
})

describe('imageToShow', () => {
  it('falls back to the glyph once the image failed, and tries again when the image changes', () => {
    expect(imageToShow(agent({ avatar_image: IMAGE }), null)).toBe(IMAGE)
    expect(imageToShow(agent({ avatar_image: IMAGE }), IMAGE)).toBeNull()
    expect(imageToShow(agent({ avatar_image: 'data:image/webp;base64,UklGRg==' }), IMAGE)).toBe('data:image/webp;base64,UklGRg==')
  })

  it('has nothing to show for a member without an image', () => {
    expect(imageToShow(agent(), null)).toBeNull()
    expect(imageToShow(agent({ avatar_image: null }), null)).toBeNull()
  })
})

describe('Av for a person', () => {
  const person = (extra: Partial<Member> = {}) => agent({ kind: 'human', avatar: 'AN', ...extra })

  it('shows their picture instead of the initials, in the round tile', () => {
    const html = render(person({ avatar_image: IMAGE }), 's40')
    expect(html).toContain(`<img src="${IMAGE}"`)
    expect(html).toContain('av s40 has-img')
    expect(html).not.toContain('agent')
    expect(html).not.toContain('AN')
  })

  it('keeps the initials when there is no picture, or a cached record from before the field', () => {
    for (const m of [person(), person({ avatar_image: null })]) {
      const html = render(m)
      expect(html).toContain('AN')
      expect(html).not.toContain('<img')
    }
  })
})

describe('Mention', () => {
  const renderMention = (id: string) =>
    renderToStaticMarkup(
      <MemoryRouter>
        <Mention id={id} />
      </MemoryRouter>,
    )

  it('renders a known project as a chip with its icon and name, linking to the project', () => {
    projects.p_1 = { id: 'p_1', key: 'ZIR', name: 'Zirkular', next_number: 1, created_at: 1 }
    const html = renderMention('p_1')
    expect(html).toContain('class="mention"')
    expect(html).toContain('href="/project/p_1"')
    expect(html).toContain('Zirkular')
    expect(html).toContain('<svg')
    expect(html).not.toContain('@p_1')
    delete projects.p_1
  })

  it('keeps an unknown project id as its plain fallback and never guesses a name', () => {
    expect(renderMention('p_deleted')).toContain('@p_deleted')
  })
})
