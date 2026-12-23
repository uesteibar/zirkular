import { inDesktopApp } from '../push/desktop'
import { onMac } from './appWindow'

type Key = Pick<KeyboardEvent, 'key' | 'code'>
type Chord = Key & Pick<KeyboardEvent, 'metaKey' | 'ctrlKey' | 'shiftKey' | 'altKey'>

const DIGIT = /^[1-9]$/
/** A French keyboard types `&` there: the key still says which one it is. */
const DIGIT_CODE = /^Digit([1-9])$/

/** The place in the list that a digit names, from 0. */
export function placeOf({ key, code }: Key): number | null {
  const digit = DIGIT.test(key) ? key : DIGIT_CODE.exec(code)?.[1]
  return digit ? Number(digit) - 1 : null
}

/** Cmd+1..9, or Ctrl+1..9 on Linux, in the desktop app: the place in the list that it opens. A browser keeps these keys for its tabs. */
export function chordPlace(e: Chord): number | null {
  if (!inDesktopApp() || e.shiftKey || e.altKey) return null
  const held = onMac() ? e.metaKey && !e.ctrlKey : e.ctrlKey && !e.metaKey
  return held ? placeOf(e) : null
}

/** The keys that open the workspace at this place, as this window takes them. */
export function placeKeys(place: number): string | undefined {
  const digit = String(place + 1)
  if (!DIGIT.test(digit)) return undefined
  if (!inDesktopApp()) return `G then ${digit}`
  return onMac() ? `⌘${digit}` : `Ctrl+${digit}`
}
