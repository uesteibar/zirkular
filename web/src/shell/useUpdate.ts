import { useEffect } from 'react'
import { create } from 'zustand'
import { api, type UpdateNotice } from '../api'
import { remember, stored } from '../ui/state'

/** The version this device was told to stop showing. */
const HIDDEN_KEY = 'zk-update-hidden'
const ASK_AGAIN_MS = 24 * 60 * 60 * 1000

export const updateLabel = (notice: UpdateNotice) => `Update to ${notice.newest}`

export const useUpdate = create<{
  notice: UpdateNotice | null
  /** Written here so that the line goes at once; the device keeps it. */
  hidden: string | null
  /** What the card is open over. */
  open: Element | null
}>(() => ({ notice: null, hidden: null, open: null }))

const shown = (notice: UpdateNotice | null, hidden: string | null) => (notice && notice.newest !== (hidden ?? stored(HIDDEN_KEY, '')) ? notice : null)

/** For a caller outside React, such as an open menu. */
export const updateNow = () => shown(useUpdate.getState().notice, useUpdate.getState().hidden)

/** The newer release to tell of, or null. */
export function useShownUpdate(): UpdateNotice | null {
  const notice = useUpdate((s) => s.notice)
  const hidden = useUpdate((s) => s.hidden)
  return shown(notice, hidden)
}

export const openUpdate = (anchor: Element) => useUpdate.setState({ open: anchor })
export const closeUpdate = () => useUpdate.setState({ open: null })

export function hideUpdate(version: string) {
  remember(HIDDEN_KEY, version)
  useUpdate.setState({ hidden: version, open: null })
}

/** Asks the server on load, and again when the tab comes back a day or more later. */
export function useAskForUpdate() {
  useEffect(() => {
    let asked = 0
    const ask = () => {
      asked = Date.now()
      // A failure keeps what was last heard.
      api.update().then(
        (notice) => useUpdate.setState({ notice }),
        () => {},
      )
    }
    const onBack = () => {
      if (document.visibilityState === 'visible' && Date.now() - asked >= ASK_AGAIN_MS) ask()
    }
    ask()
    document.addEventListener('visibilitychange', onBack)
    return () => document.removeEventListener('visibilitychange', onBack)
  }, [])
}
