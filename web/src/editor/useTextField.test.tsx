// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { ApiError, OFFLINE_WRITE_REASON, UNREACHABLE, type Member } from '../api'
import { useSession } from '../session'
import { resetToasts } from '../ui/toast'
import { lastToast } from '../ui/toast.testkit'
import type { TextField } from './textField'
import { SAVE_FAILED_MESSAGE, useTextField } from './useTextField'

let root: Root
let typed = 0

beforeEach(() => {
  Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true })
  useSession.setState({ member: { id: 'u1' } as Member })
  root = createRoot(document.createElement('div'))
})
afterEach(() => {
  act(() => root.unmount())
  resetToasts()
})

/** Types into a title whose write fails with `error`, and returns what the app says. */
async function said(error: Error) {
  // A field with unsaved text is kept under its name, so each try has its own.
  const id = `ZIR-${++typed}`
  let field!: TextField
  function Title() {
    field = useTextField({ id, field: 'title', stored: 'First', write: () => Promise.reject(error) })
    return null
  }
  act(() => root.render(<Title />))
  await act(async () => {
    field.focus()
    field.type('Second', 'Second')
    await field.flush()
  })
  const { message, actionLabel } = lastToast()!
  return { message, actionLabel }
}

describe('text that could not be saved', () => {
  it('says the app is offline when the server is out of reach, and offers to try again', async () => {
    expect(await said(new ApiError(0, UNREACHABLE, OFFLINE_WRITE_REASON))).toEqual({ message: OFFLINE_WRITE_REASON, actionLabel: 'Retry' })
  })

  it('says the text is still here otherwise', async () => {
    expect((await said(new Error('no'))).message).toBe(SAVE_FAILED_MESSAGE)
  })
})
