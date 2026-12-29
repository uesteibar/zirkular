import { useReplica } from '../replica/store'
import { showToast } from '../ui/toast'
import { useMenu } from '../ui/menu'
import { keepSpot, spotOf } from './fieldSpot'
import { openIssueMenu } from './issueMenus'
import { moveHold } from './move'
import { propertyAnchor } from './propertyAnchor'
import { showingKind, type ChordKind } from './propertyChords'
import { useChordKeys } from './useChordKeys'

/** The property chords of the open issue page: while someone types in one of its fields. */
export function usePageChords(key: string) {
  useChordKeys((target) => {
    const sigOf = (kind: ChordKind) => `${kind}:${key}`
    const here = !!useReplica.getState().view.issues[key]
    return {
      inScope: here && (!!spotOf(target) || !!showingKind(useMenu.getState().menu?.sig, sigOf)),
      own: null,
      sigOf,
      offered: () => true,
      open: (kind, extra) => {
        const anchor = propertyAnchor(kind)
        if (!anchor) return
        if (kind === 'project') {
          const hold = moveHold(useReplica.getState().view, key, Date.now())
          if (hold) return showToast(hold, 'x')
          keepSpot(key, document.activeElement)
        }
        openIssueMenu(kind, key, anchor, extra)
      },
    }
  })
}
