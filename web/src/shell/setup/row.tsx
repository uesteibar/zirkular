// The one row of More that a phone has for the first steps.
import { Icon } from '../../ui/icons'
import type { MenuItem } from '../../ui/menu'
import { GET_STARTED } from '../getStarted'
import { rows } from './rules'
import type { SetUpNow } from './useSetUp'

export const PAGE_ROW = 'get-started-page'
export const ALL_DONE = 'You are set up'

/** The step that is next, and how many are behind. */
export function pageRow({ s }: SetUpNow): MenuItem {
  const all = rows(s)
  const open = all.find((row) => row.state === 'next' || row.state === 'busy')
  const done = all.filter((row) => row.state === 'done').length
  return { id: PAGE_ROW, label: GET_STARTED, sub: open?.text ?? ALL_DONE, note: `${done} of ${all.length}`, lead: <Icon name="list-checks" size="sm" className="su-row-icon" /> }
}

/** Whether the dot on More shows: the page is closed, and it is the person's turn. */
export const isTheirTurn = ({ s, place }: SetUpNow) => place === 'shut' && rows(s).some((row) => row.state === 'next')
