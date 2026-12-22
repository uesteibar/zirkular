import { renderToStaticMarkup } from 'react-dom/server'
import { afterEach, describe, expect, it } from 'vitest'
import type { Me } from '../api'
import { useSession } from '../session'
import { Join } from './Invite'

const ana = { id: 'u1', name: 'Ana', kind: 'human', email: 'ana@example.com' } as Me
/** A static render reads the store's initial state, so who is signed in goes there. */
const session = (state: object) => Object.assign(useSession.getInitialState(), state)
const title = (workspace?: { slug: string; name: string }) =>
  /<h1>(.*?)<\/h1>/.exec(renderToStaticMarkup(<Join workspace={workspace} accept={async () => {}} />))?.[1]
const acme = { slug: 'acme', name: 'Acme' }

afterEach(() => void session({ status: 'signed-out', member: null }))

describe('the page of an invite that works', () => {
  it('says to someone new which workspace it is for', () => {
    expect(title(acme)).toBe('Join Acme')
  })

  it('says it to whoever is signed in too', () => {
    session({ status: 'signed-in', member: ana })
    expect(title(acme)).toBe('Join Acme')
  })

  it('still lets in when the server could not say which one', () => {
    expect(title()).toBe('Join a workspace')
  })
})
