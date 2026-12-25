/**
 * `load`, for code that is fetched when first needed and may be out of reach. A failure would take the whole
 * page with it, so this stays waiting instead and the fallback stays on screen. Nothing tries again: the browser
 * remembers a failed import until the page is loaded anew, which is why `keepEditors` fetches early.
 */
export const staysWaiting = <T>(load: () => Promise<T>): Promise<T> => load().catch(() => new Promise<T>(() => {}))
