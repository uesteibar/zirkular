import { describe, expect, it } from 'vitest'
import { defaultAssignee } from './newIssue'

describe('the assignee a new issue starts with', () => {
  it('is me on My issues and unassigned elsewhere', () => {
    expect(defaultAssignee('/my', 'u1')).toBe('u1')
    expect(defaultAssignee('/project/p1', 'u1')).toBeNull()
    expect(defaultAssignee('/my', null)).toBeNull()
  })
})
