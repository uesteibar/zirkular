import { create } from 'zustand'
import { useReplica } from '../../replica/store'
import type { View, ViewDisplay, ViewFilter } from '../../replica/types'
import { createView, updateView } from '../../replica/viewActions'
import { path } from '../../shell/routes'
import { workspaceLeft } from '../../shell/workspace'
import { showToast } from '../../ui/toast'
import { sameFilters } from '../filters'
import { sendAs, type SentAs } from '../unsent'
import type { FormOpener } from './focus'
import { changeDevice, deviceDisplay, type DisplaySettings } from './device'

/** A page that lists issues by filters: a view of a project, its All issues (no `viewId`), or All projects (`ALL_PAGE`). */
export type PageRef = { projectId: string; viewId: string | null }

/** What a view shows here that differs from what is saved. Untouched parts are not in it: they follow the server. */
type Change = { filters?: ViewFilter[]; display?: Partial<ViewDisplay> }

/** The form that names a view: a new one, or `viewId`. While it is open the page shows its filters and display. */
export type ViewForm = PageRef & { mode: 'new' | 'edit'; name: string; filters: ViewFilter[]; display: ViewDisplay; busy: boolean; opener: FormOpener; sent?: SentAs }

type Views = {
  /** By view. In memory: they last while the app is open. */
  changes: Record<string, Change>
  /** The filters of All issues by project, and of All projects. In memory too. */
  filters: Record<string, ViewFilter[]>
  /** Whether you folded Done in a view, whatever its switch says. */
  doneFolds: Record<string, boolean>
  form: ViewForm | null
  /** The view each project's page showed last, null for All issues: where an issue leads back to. */
  last: Record<string, string | null>
}

export const useViews = create<Views>(() => ({ changes: {}, filters: {}, doneFolds: {}, form: null, last: {} }))

const NO_FILTERS: ViewFilter[] = []

const savedView = (id: string | null): View | undefined => (id ? useReplica.getState().view.views[id] : undefined)
/** The form, when it is open over this page. */
const formOver = ({ projectId, viewId }: PageRef) => {
  const { form } = useViews.getState()
  return form?.projectId === projectId && form.viewId === viewId ? form : null
}

const without = <T>(all: Record<string, T>, id: string): Record<string, T> => {
  const { [id]: _gone, ...rest } = all
  return rest
}

/** What of `change` still differs from the view, or null when nothing does. */
function differing(view: View, { filters, display = {} }: Change): Change | null {
  const keys = (Object.keys(display) as (keyof ViewDisplay)[]).filter((k) => display[k] !== view.display[k])
  const left: Change = {
    ...(filters && !sameFilters(filters, view.filters) ? { filters } : {}),
    ...(keys.length ? { display: Object.fromEntries(keys.map((k) => [k, display[k]])) } : {}),
  }
  return Object.keys(left).length ? left : null
}

function hold(id: string, change: Change) {
  const view = savedView(id)
  const left = view ? differing(view, change) : change
  useViews.setState((s) => ({ changes: left ? { ...s.changes, [id]: left } : without(s.changes, id) }))
}

// A change the server has come to say is over: a later change there is not undone by it.
useReplica.subscribe(({ view }, before) => {
  if (view.views === before.view.views) return
  for (const [id, change] of Object.entries(useViews.getState().changes)) if (view.views[id] && view.views[id] !== before.view.views[id]) hold(id, change)
})

export const isChanged = (id: string) => !!useViews.getState().changes[id]

/** The filters in force on a page. */
export function filtersOf(page: PageRef): ViewFilter[] {
  const { changes, filters } = useViews.getState()
  const view = savedView(page.viewId)
  return formOver(page)?.filters ?? (view ? (changes[view.id]?.filters ?? view.filters) : (filters[page.projectId] ?? NO_FILTERS))
}

/** The display in force on a page: the view's with your change, or this device's. */
export function displayOf(page: PageRef): DisplaySettings {
  const form = formOver(page)
  if (form) return form.display
  const view = savedView(page.viewId)
  return view ? { ...view.display, ...useViews.getState().changes[view.id]?.display } : deviceDisplay(page.projectId)
}

const patchForm = (to: Partial<ViewForm>) => useViews.setState((s) => (s.form ? { form: { ...s.form, ...to } } : s))

export function setFilters(page: PageRef, filters: ViewFilter[]) {
  if (formOver(page)) patchForm({ filters })
  else if (page.viewId) hold(page.viewId, { ...useViews.getState().changes[page.viewId], filters })
  else useViews.setState((s) => ({ filters: { ...s.filters, [page.projectId]: filters } }))
}

export function changeDisplay(page: PageRef, to: Partial<DisplaySettings>) {
  // Only My issues and All projects group by project, and they have neither views nor a form.
  const display = to as Partial<ViewDisplay>
  const form = formOver(page)
  if (page.viewId && to.done !== undefined) unfold(page.viewId)
  if (form) patchForm({ display: { ...form.display, ...display } })
  else if (page.viewId) {
    const change = useViews.getState().changes[page.viewId]
    hold(page.viewId, { ...change, display: { ...change?.display, ...display } })
  } else changeDevice(page.projectId, to)
}

export const foldDone = (viewId: string, open: boolean) => useViews.setState((s) => ({ doneFolds: { ...s.doneFolds, [viewId]: open } }))
const unfold = (viewId: string) => useViews.setState((s) => ({ doneFolds: without(s.doneFolds, viewId) }))

export function resetView(id: string) {
  unfold(id)
  useViews.setState((s) => ({ changes: without(s.changes, id) }))
}

export const rememberPage = ({ projectId, viewId }: PageRef) => useViews.setState((s) => ({ last: { ...s.last, [projectId]: viewId } }))

/** The way back to a project's page: the view it showed last, or All issues when that is gone. */
export function wayBack(projectId: string): string {
  const id = useViews.getState().last[projectId] ?? null
  return id && savedView(id) ? path.view(projectId, id) : path.project(projectId)
}

/** Board and List swap; Daily goes to Board. */
export const toggleLayout = (page: PageRef) => changeDisplay(page, { layout: displayOf(page).layout === 'board' ? 'list' : 'board' })

/** The project's All issues shows only this epic, in place of the filters it had. */
export const showOnlyEpic = (projectId: string, epicId: string) => setFilters({ projectId, viewId: null }, [{ field: 'epic', op: 'is', values: [epicId] }])

const saidSaved = (projectId: string) => showToast(`View saved for everyone in ${useReplica.getState().view.projects[projectId]?.name ?? 'the project'}`)

/** Saves your change for everyone. A refused one comes back, under what you changed since. */
export async function saveView(id: string) {
  const change = useViews.getState().changes[id]
  const view = savedView(id)
  if (!change || !view) return
  const left = workspaceLeft()
  // The change is gone as soon as the view says it: the write shows at once.
  const sent = updateView(id, change)
  if (await sent) {
    if (!left()) saidSaved(view.project_id)
    return
  }
  const since = useViews.getState().changes[id]
  hold(id, { ...change, ...since, display: { ...change.display, ...since?.display } })
}

const open = (page: PageRef, form: Pick<ViewForm, 'mode' | 'name' | 'opener'>) =>
  useViews.setState({ form: { ...page, ...form, filters: filtersOf(page), display: displayOf(page) as ViewDisplay, busy: false } })

/** A new view, from what is on screen. */
export const openNewForm = (page: PageRef, opener: FormOpener = 'add') => open(page, { mode: 'new', name: '', opener })
export const openEditForm = (page: PageRef) => open(page, { mode: 'edit', name: savedView(page.viewId)?.name ?? '', opener: 'edit' })
export const setFormName = (name: string) => patchForm({ name })
export const cancelForm = () => useViews.setState({ form: null })

/** What the form was opened over is saved now, in the view it made or edited. */
function settle({ projectId, viewId }: ViewForm) {
  if (viewId) resetView(viewId)
  else useViews.setState((s) => ({ filters: without(s.filters, projectId) }))
}

async function submitNew(form: ViewForm, name: string): Promise<string | null> {
  const body = { name, filters: form.filters, display: form.display }
  const sent = sendAs(form.sent, JSON.stringify([form.projectId, body]))
  patchForm({ sent })
  return createView(form.projectId, body, sent.key)
}

async function submitEdit(form: ViewForm, name: string): Promise<string | null> {
  const view = savedView(form.viewId)
  if (!view) return null
  const patch = { ...(name === view.name ? {} : { name }), ...differing(view, form) }
  return !Object.keys(patch).length || (await updateView(view.id, patch)) ? view.id : null
}

/** Saves the form. Resolves to the view it made or edited; null when it was not sent or was refused, and the form stays. */
export async function submitForm(): Promise<string | null> {
  const { form } = useViews.getState()
  const name = form?.name.trim()
  if (!form || !name || form.busy) return null
  patchForm({ busy: true })
  const left = workspaceLeft()
  const id = await (form.mode === 'new' ? submitNew : submitEdit)(form, name)
  if (left()) return null
  if (!id) {
    patchForm({ busy: false })
    return null
  }
  saidSaved(form.projectId)
  // Canceled while it was on its way: it was made all the same, and nobody waits for it here.
  if (!useViews.getState().form?.busy) return null
  settle(form)
  cancelForm()
  return id
}
