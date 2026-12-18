import { useCallback } from 'react'
import { useSearchParams } from 'react-router'
import { path } from '../../shell/routes'

/** The three proposals for the inbox with several requests on one issue (ZIR-16). */
export const VARIANTS = ['a', 'b', 'c'] as const
export type Variant = (typeof VARIANTS)[number]
export const DEFAULT_VARIANT: Variant = 'a'
export const VARIANT_PARAM = 'v'

export const VARIANT_NAME: Record<Variant, string> = {
  a: 'A · Agenda',
  b: 'B · Decision sheet',
  c: 'C · Threaded list',
}

export function parseVariant(raw: string | null | undefined, fallback: Variant = DEFAULT_VARIANT): Variant {
  const v = raw?.toLowerCase()
  return VARIANTS.find((x) => x === v) ?? fallback
}

/** An inbox link that keeps the variant being looked at. */
export const inboxTo = (variant: Variant, id?: string) => `${path.inbox(id)}?${VARIANT_PARAM}=${variant}`

const STORE_KEY = 'zirkular.zir16.variant'
const storage = () => (typeof sessionStorage === 'undefined' ? null : sessionStorage)
const remembered = () => parseVariant(storage()?.getItem(STORE_KEY))

/** `?v=` picks the variant; without it the one chosen last in this tab stays. */
export function useVariant(): [Variant, (v: Variant) => void] {
  const [params, setParams] = useSearchParams()
  const variant = parseVariant(params.get(VARIANT_PARAM), remembered())
  const set = useCallback(
    (v: Variant) => {
      storage()?.setItem(STORE_KEY, v)
      setParams((p) => (p.set(VARIANT_PARAM, v), p), { replace: true })
    },
    [setParams],
  )
  return [variant, set]
}
