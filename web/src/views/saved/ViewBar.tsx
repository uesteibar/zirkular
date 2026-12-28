import type { ReactNode } from 'react'
import type { ViewFilter } from '../../replica/types'
import { ALL_PAGE } from '../../ui/state'
import { FilterChips } from './FilterChips'
import { FORM_OPENER_ATTR, keepFocus } from './focus'
import { openNewForm, resetView, saveView, setFilters, useViews, type PageRef } from './page'
import { targetOf } from './usePage'

/** A button of the bar that ends the bar with what it does. */
function Ending({ className, onPress, children }: { className: string; onPress: () => void; children: ReactNode }) {
  return (
    <button
      className={className}
      onClick={() => {
        keepFocus()
        onPress()
      }}
    >
      {children}
    </button>
  )
}

const NameIt = ({ page, children }: { page: PageRef; children: ReactNode }) => (
  <button className="btn" {...{ [FORM_OPENER_ATTR]: 'save' }} onClick={() => openNewForm(page, 'save')}>
    {children}
  </button>
)

/** What can be done with your change to a view. */
const ViewActions = ({ page, viewId }: { page: PageRef; viewId: string }) => (
  <>
    <Ending className="btn ghost" onPress={() => resetView(viewId)}>
      Reset
    </Ending>
    <NameIt page={page}>Save as new</NameIt>
    <Ending className="btn primary" onPress={() => void saveView(viewId)}>
      Save
    </Ending>
  </>
)

/** What can be done with the filters of a page that is no view. All projects has no views to save them in. */
const FilterActions = ({ page }: { page: PageRef }) => (
  <>
    <Ending className="btn ghost" onPress={() => setFilters(page, [])}>
      Clear
    </Ending>
    {page.projectId !== ALL_PAGE && <NameIt page={page}>Save view</NameIt>}
  </>
)

/** Whether the page shows something that is not saved: your change to a view, or filters on All issues or All projects. */
export const useUnsaved = ({ viewId }: PageRef, filters: ViewFilter[]) => {
  const changed = useViews((s) => !!viewId && !!s.changes[viewId])
  return viewId ? changed : filters.length > 0
}

/** Under the pills while something is not saved: the filters, and what to do with them. */
export function ViewBar({ page, filters }: { page: PageRef; filters: ViewFilter[] }) {
  return (
    <div className="vbar" role="region" aria-label="Unsaved changes">
      <FilterChips filters={filters} target={targetOf(page)} />
      <div className="vbar-acts">{page.viewId ? <ViewActions page={page} viewId={page.viewId} /> : <FilterActions page={page} />}</div>
    </div>
  )
}
