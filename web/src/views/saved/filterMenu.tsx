import { useReplica } from '../../replica/store'
import type { FilterField, ViewFilter } from '../../replica/types'
import { Icon } from '../../ui/icons'
import { openMenu, type MenuConfig, type MenuItem } from '../../ui/menu'
import { FILTER_FIELDS, filterOf, toggleValue } from '../filters'
import { FIELD, fieldValues } from './values'

/** A list of filters that menus and chips change. */
export type FilterTarget = {
  /** Tells its menus from those of another list. */
  sig: string
  /** The project whose epics it offers; without one there is no Epic filter. */
  projectId?: string
  get: () => ViewFilter[]
  set: (filters: ViewFilter[]) => void
}

const TITLE = 'Filter'
const FIELD_ROW = 'field'
const SEPARATOR = ':'
const rowId = (field: string, value: string) => field + SEPARATOR + value

const fieldsOf = ({ projectId }: FilterTarget) => FILTER_FIELDS.filter((f) => f !== 'epic' || !!projectId)

const chosen = (target: FilterTarget, field: FilterField) => filterOf(target.get(), field)?.values ?? []

const valueItems = (target: FilterTarget, field: FilterField): MenuItem[] =>
  fieldValues(useReplica.getState().view, field, chosen(target, field), target.projectId).map(({ value, ...row }) => ({ ...row, id: rowId(field, value) }))

const fieldItems = (target: FilterTarget): MenuItem[] =>
  fieldsOf(target).map((f) => ({ id: rowId(FIELD_ROW, f), label: FIELD[f].label, lead: <Icon name={FIELD[f].icon} size="sm" />, count: chosen(target, f).length, stays: true, opens: true }))

/** The values of every field, for what is typed in the first list: found by their name or their field's. */
const everyValue = (target: FilterTarget): MenuItem[] =>
  fieldsOf(target).flatMap((f) => valueItems(target, f).map((row) => ({ ...row, search: `${FIELD[f].label} ${row.label}`, note: FIELD[f].label })))

/** What both lists have in common: many values are ticked, and each tick shows at once. */
const ticking = (target: FilterTarget): Pick<MenuConfig, 'kind' | 'multi' | 'selected' | 'items' | 'onPick'> => ({
  kind: 'pick',
  multi: true,
  items: [],
  selected: () => target.get().flatMap((f) => f.values.map((v) => rowId(f.field, v))),
  onPick: (id) => {
    const at = id.indexOf(SEPARATOR)
    target.set(toggleValue(target.get(), id.slice(0, at) as FilterField, id.slice(at + 1)))
  },
})

/** The fields, each of which opens its values. Typing searches the values of all of them. */
export function openFilterMenu(anchor: Element, target: FilterTarget) {
  const tick = ticking(target)
  openMenu(anchor, {
    ...tick,
    sig: `filter-${target.sig}`,
    title: TITLE,
    placeholder: 'Filter…',
    quietSearch: true,
    itemsNow: (typed) => (typed ? everyValue(target) : fieldItems(target)),
    onPick: (id) => {
      const field = fieldsOf(target).find((f) => id === rowId(FIELD_ROW, f))
      if (field) openValuesMenu(anchor, target, field, () => openFilterMenu(anchor, target))
      else tick.onPick(id)
    },
  })
}

/** The values of one field. `onBack` leads to the fields it was opened from. */
export function openValuesMenu(anchor: Element, target: FilterTarget, field: FilterField, onBack?: () => void) {
  openMenu(anchor, {
    ...ticking(target),
    sig: `filter-${target.sig}-${field}`,
    title: FIELD[field].label,
    placeholder: `${FIELD[field].label}…`,
    quietSearch: true,
    itemsNow: () => valueItems(target, field),
    onBack,
  })
}
