import { describe, expect, it, vi } from 'vitest'
import { useReplica } from '../replica/store'
import { keepEditors } from './keepEditors'

const fetched: string[] = []
vi.mock('./DescriptionEdit', () => (fetched.push('description'), {}))
vi.mock('./CommentBox', () => (fetched.push('comment'), {}))

describe('the code of the editors', () => {
  it('is fetched while the server is there, before any issue is opened, and never without it', async () => {
    useReplica.setState({ live: false })
    const stop = keepEditors()
    await vi.dynamicImportSettled()
    expect(fetched).toEqual([])

    useReplica.setState({ live: true })
    await vi.dynamicImportSettled()
    expect(fetched.sort()).toEqual(['comment', 'description'])
    stop()
  })
})
