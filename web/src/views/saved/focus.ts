/** Marks what opens the form that names a view, so that the focus goes back there when it closes. */
export const FORM_OPENER_ATTR = 'data-opens-form'
export type FormOpener = 'add' | 'save' | 'edit'

const openPill = () => document.querySelector<HTMLElement>('.ptabs [role="tab"][aria-selected="true"]')

/** A button that took itself away left the focus nowhere: it goes to the open pill, or to the Filter button where there are no pills. */
export function keepFocus(first?: HTMLElement | null) {
  setTimeout(() => {
    if (document.activeElement && document.activeElement !== document.body) return
    const to = (first?.isConnected && first) || openPill() || document.querySelector<HTMLElement>('.view-btn')
    to?.focus({ preventScroll: true })
  })
}

/** After the form closed. */
export const focusOpener = (opener: FormOpener) => keepFocus(document.querySelector<HTMLElement>(`[${FORM_OPENER_ATTR}="${opener}"]`))
