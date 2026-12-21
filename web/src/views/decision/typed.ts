const NUMBER_TEXT = /^[+-]?(\d+\.?\d*|\.\d+)(e[+-]?\d+)?$/i
const SNAP_SCALE = 1e9

export const clamp = (n: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, n))

/** Snap to the step from `from`, rounded so float dust (0.1 + 0.2) does not survive. */
export const snap = (n: number, step: number, from: number) => {
  if (step <= 0) return n
  const snapped = from + Math.round((n - from) / step) * step
  return Math.round(snapped * SNAP_SCALE) / SNAP_SCALE
}

/** A number typed into a field, or null while the text is not one yet (empty, "-", "."). */
export const parseTyped = (raw: string): number | null => {
  const s = raw.replace(/,/g, '').trim()
  if (!NUMBER_TEXT.test(s)) return null
  const n = Number(s)
  return Number.isFinite(n) ? n : null
}

/** What a typed `n` commits to: snapped to the step from `min`, then inside the bounds. */
export const commitNumber = (n: number, min: number, max: number, step: number) => clamp(snap(n, step, min), min, max)

/** The range `a`..`z` commits to: both ends snapped and inside the bounds, `a` never past `z`. */
export const commitRange = (a: number, z: number, min: number, max: number, step: number): [number, number] => {
  const lo = clamp(snap(a, step, min), min, z)
  const hi = clamp(snap(z, step, min), lo, max)
  return [lo, hi]
}

/** An edit of the To end: From stays, To snaps and stops at From. */
export const commitRangeTo = (lo: number, z: number, min: number, max: number, step: number): [number, number] => [lo, clamp(snap(z, step, min), lo, max)]

/**
 * The text a focused field shows: what the user typed while it still stands for the field's value
 * (it commits to it, or it commits nothing and the value has not moved since `typedAt`);
 * otherwise `fallback`, because a slider, stepper or other field changed the value under it.
 */
export const typedTextToShow = (typed: string, typedAt: number, value: number, fallback: string, commitOf: (n: number) => number) => {
  const n = parseTyped(typed)
  const stands = n === null ? value === typedAt : commitOf(n) === value
  return stands ? typed : fallback
}
