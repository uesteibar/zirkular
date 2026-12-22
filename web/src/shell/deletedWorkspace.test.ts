import { describe, expect, it } from 'vitest'
import { restorable, RESTORE_MS } from './deletedWorkspace'

const NOW = 1_800_000_000_000
const lab = { slug: 'lab', name: 'Lab', at: NOW }
const kept = JSON.stringify(lab)

describe('the workspace that Undo can still bring back after a reload', () => {
  it('is the one just deleted, until the server forgets it', () => {
    expect(restorable(kept, NOW + 1)).toEqual(lab)
    expect(restorable(kept, NOW + RESTORE_MS - 1)).toEqual(lab)
    expect(restorable(kept, NOW + RESTORE_MS)).toBeNull()
  })

  it.each(['', 'null', '{', '{"slug":"lab"}'])('is none when what was kept is %j', (raw) => {
    expect(restorable(raw, NOW)).toBeNull()
  })
})
