import { deleteIssue } from '../replica/actions'
import { path } from '../shell/routes'
import { copyText } from '../ui/clipboard'
import { showToast } from '../ui/toast'

async function copy(text: string, done: string, icon = 'check') {
  const ok = await copyText(text)
  showToast(ok ? done : 'Copy failed', ok ? icon : 'x')
}

export const copyLink = (key: string) => copy(window.location.origin + path.issue(key), 'Link copied', 'link')

export const copyKey = (key: string) => copy(key, 'Key copied')

/** Delete from a list or a board: the issue leaves at once, with an Undo that restores it. */
export function deleteFromList(key: string) {
  const pending = deleteIssue(key)
  if (pending) showToast(`${key} deleted`, 'trash-2', () => void pending.undo())
}
