import { createContext } from 'react'

/** Where a page puts its title and its buttons in the bar. Each is `null` until the bar has drawn it. */
export type BarSlots = { title: HTMLElement | null; actions: HTMLElement | null }

/** `null` where there is no bar, on a phone: a page then has a row of its own for them. */
export const BarSlotsContext = createContext<BarSlots | null>(null)
