/** What can reach the foot of a phone's screen and a message must not cover: the comment box, a bar of actions, a dialog's buttons, the banner to the app. */
export const IN_THE_WAY = '.composer-box, .rq-d-actions, .ans-row, .modal-f, .open-app'
export const PHONE_QUERY = '(max-width: 760px)'
const GAP = 8

export type Span = { top: number; bottom: number }

/** Where the bottom of a stack `height` high goes: at `foot`, or above what is in its way. */
export function clearEdge(foot: number, height: number, obstacles: Span[]): number {
  let edge = foot
  for (const o of [...obstacles].sort((a, b) => b.bottom - a.bottom)) if (o.bottom > edge - height && o.top < edge) edge = o.top - GAP
  // No room above: better where it always is than off the screen.
  return edge - height < 0 ? foot : edge
}
