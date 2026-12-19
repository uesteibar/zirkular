import { useEffect } from 'react'
import { useUi } from '../ui/state'

const FLASH_CLASS = { kcard: 'kflash', row: 'flash' }

/** Once an issue that was just created shows on the page, flash it and bring it into view. */
export function useFlash() {
  const key = useUi((s) => s.flash)
  useEffect(() => {
    if (!key) return
    const el = document.querySelector(`.row[data-key="${key}"], .kcard[data-key="${key}"]`)
    if (!el) return
    el.classList.add(el.classList.contains('kcard') ? FLASH_CLASS.kcard : FLASH_CLASS.row)
    el.scrollIntoView({ block: 'nearest', inline: 'nearest' })
    useUi.getState().setFlash(null)
  }, [key])
}

const CARD_FLASH = [{ boxShadow: '0 0 0 4px #e4e4e8' }, { boxShadow: '0 0 0 0 #e4e4e8' }]
const CARD_FLASH_MS = 1200
const CARD_FLASH_EASING = 'cubic-bezier(.22,1,.36,1)'

/** Flashes the card inside an activity block, so a jump to it shows where it landed. */
export function flashCard(block: Element | null | undefined) {
  block?.querySelector('.card')?.animate(CARD_FLASH, { duration: CARD_FLASH_MS, easing: CARD_FLASH_EASING })
}
