import { useMemo } from 'react'
import { encode } from 'uqr'

/** Light modules around the code, as the QR spec asks, so a camera finds its edge. */
const QUIET_MODULES = 4
/** About how wide the code is drawn; each module gets a whole number of pixels, so it stays sharp. */
const TARGET_PX = 232
const LIGHT = '#fff'
const DARK = '#000'

/** The dark modules as one path, a rectangle per run of dark modules in a row. */
function darkPath(data: boolean[][]): string {
  let d = ''
  data.forEach((row, y) => {
    let x = 0
    while (x < row.length) {
      if (!row[x]) {
        x++
        continue
      }
      const start = x
      while (x < row.length && row[x]) x++
      d += `M${start} ${y}h${x - start}v1h${start - x}z`
    }
  })
  return d
}

/** A black-on-white QR code of `text`, the same in light and dark theme. */
export function Qr({ text, label, off }: { text: string; label: string; off?: boolean }) {
  const qr = useMemo(() => encode(text, { ecc: 'M', border: QUIET_MODULES }), [text])
  const px = qr.size * Math.max(1, Math.floor(TARGET_PX / qr.size))
  return (
    <svg
      className={'qr' + (off ? ' off' : '')}
      role="img"
      aria-label={label}
      width={px}
      height={px}
      viewBox={`0 0 ${qr.size} ${qr.size}`}
      shapeRendering="crispEdges"
    >
      <rect width={qr.size} height={qr.size} fill={LIGHT} />
      <path d={darkPath(qr.data)} fill={DARK} />
    </svg>
  )
}
