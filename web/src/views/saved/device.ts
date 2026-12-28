import type { ViewDisplay } from '../../replica/types'
import { ALL_PAGE, dailyGroupOf, layoutOf, MY_PAGE, useUi } from '../../ui/state'
import { canceledKey, doneKey, type Grouping } from '../board/lanes'
import type { DailyGrouping } from '../daily/grouping'

/** What the Display panel sets. My issues and All projects also group by project, which a saved view never does. */
export type DisplaySettings = Omit<ViewDisplay, 'group' | 'daily_group'> & { group: Grouping; daily_group: DailyGrouping }

/** How the lanes of a page's list and board are split on this device. */
function groupOf(page: string, layout: DisplaySettings['layout']): Grouping {
  const { groupBy, groupByAll } = useUi.getState()
  if (page === MY_PAGE) return 'none'
  if (page === ALL_PAGE) return layout === 'board' ? groupByAll : 'project'
  return groupBy
}

/** The settings this device keeps for a page that no saved view speaks for: My issues, All projects, All issues of a project. */
export function deviceDisplay(page: string): DisplaySettings {
  const ui = useUi.getState()
  const layout = layoutOf(page)
  return {
    layout,
    group: groupOf(page, layout),
    daily_group: dailyGroupOf(page),
    done: !!ui.doneOpen[doneKey(page)],
    canceled: !!ui.canceledOpen[canceledKey(page)],
    sub_issues: ui.showSubIssues,
  }
}

export function changeDevice(page: string, to: Partial<DisplaySettings>) {
  const ui = useUi.getState()
  const now = deviceDisplay(page)
  if (to.layout) ui.setLayout(page, to.layout)
  if (to.group) (page === ALL_PAGE ? ui.setGroupByAll : ui.setGroupBy)(to.group)
  if (to.daily_group) ui.setDailyGroup(page, to.daily_group)
  if (to.done === !now.done) ui.toggleDone(doneKey(page))
  if (to.canceled === !now.canceled) ui.toggleCanceled(canceledKey(page))
  if (to.sub_issues === !now.sub_issues) ui.toggleSubIssues()
}
