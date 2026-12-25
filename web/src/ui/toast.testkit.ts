import { useToast } from './toast'

/** The newest message that shows, or null. */
export const lastToast = () => useToast.getState().toasts.filter((t) => !t.leaving && !t.vacated).at(-1) ?? null
