import { describe, expect, it } from 'vitest'
import { isBareUrl, typedLink } from './links'

describe('typedLink', () => {
  it('finds the link that ends at the caret, and how much text it takes', () => {
    expect(typedLink('See [the docs](https://example.com/a)')).toEqual({ text: 'the docs', href: 'https://example.com/a', length: '[the docs](https://example.com/a)'.length })
  })

  it('takes only the last link of the line', () => {
    expect(typedLink('[a](https://a.example) and [b](/issue/ZIR-1)')?.text).toBe('b')
  })

  it('does not link addresses the app would not link', () => {
    expect(typedLink('[x](javascript:alert(1))')).toBeNull()
  })

  it('waits for the closing parenthesis', () => {
    expect(typedLink('[a](https://a.example')).toBeNull()
  })
})

describe('isBareUrl', () => {
  it.each([
    ['https://example.com/a?b=1', true],
    [' http://example.com \n', true],
    ['see https://example.com', false],
    ['https://example.com and more', false],
    ['example.com', false],
  ])('%j -> %s', (text, expected) => {
    expect(isBareUrl(text)).toBe(expected)
  })
})
