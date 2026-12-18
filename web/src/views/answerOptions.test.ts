import { describe, expect, it } from 'vitest'
import { recommendedFirst } from './answerOptions'

const opt = (label: string, recommended = false) => ({ label, recommended })

describe('recommendedFirst', () => {
  it('puts the recommended option first and keeps the rest in order, with each one\'s original index', () => {
    const shown = recommendedFirst([opt('A'), opt('B'), opt('C', true), opt('D')])
    expect(shown.map((s) => [s.index, s.option.label])).toEqual([
      [2, 'C'],
      [0, 'A'],
      [1, 'B'],
      [3, 'D'],
    ])
  })

  it('keeps the order when nothing is recommended', () => {
    expect(recommendedFirst([opt('A'), opt('B')]).map((s) => s.index)).toEqual([0, 1])
  })
})
