import { showToast } from './toast'

/** Copy text; true when the browser allowed it. */
export async function copyText(text: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(text)
    return true
  } catch {
    return false
  }
}

/** Copy the address of the page on screen, or of another one of the app, and say so in a toast. */
export async function copyPageLink(path?: string): Promise<void> {
  const ok = await copyText(path ? window.location.origin + path : window.location.href)
  showToast(ok ? 'Link copied' : 'Copy failed', ok ? 'link' : 'x')
}

/** Copy a code block's text, without the line breaks that close it, and say so in a toast. */
export async function copyCode(code: string): Promise<void> {
  const ok = await copyText(code.replace(/\n+$/, ''))
  showToast(ok ? 'Code copied' : 'Copy failed', ok ? 'copy' : 'x')
}
