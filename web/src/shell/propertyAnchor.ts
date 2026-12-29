import { MOBILE_MAX_WIDTH } from '../ui/state'
import type { IssueMenuKind } from './issueMenus'

/**
 * What the picker of a property of the issue on screen hangs from: its control, else the block that holds the
 * properties. The rail holds them on a desktop, the chips under the title on a phone.
 */
export function propertyAnchor(kind: IssueMenuKind): Element | null {
  const scope = document.querySelector(window.innerWidth <= MOBILE_MAX_WIDTH ? '.mprops' : '.props')
  return scope && (scope.querySelector(`[data-menu="${kind}"]`) ?? scope)
}
