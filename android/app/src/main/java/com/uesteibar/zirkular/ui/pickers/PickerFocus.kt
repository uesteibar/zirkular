package com.uesteibar.zirkular.ui.pickers

/**
 * Pure focus-handoff state for screens that host pickers above an active editor (the new-issue
 * sheet and the issue page).
 *
 * - [saved]: the field/caret that had focus before a searchable picker opened, kept so closing
 *   the picker can hand focus right back before the picker's search field is disposed.
 * - [held]: the focus owner kept visually steady behind an open picker (and across the single
 *   frame of focus handoff on close) so bars and trays behind the picker never jump.
 */
data class PickerFocusState<T>(
    val saved: T? = null,
    val held: T? = null,
)

/** Result of closing a picker: the next state plus the focus target to restore immediately, if any. */
data class PickerCloseResult<T>(
    val state: PickerFocusState<T>,
    val restore: T?,
)

/**
 * Records [currentFocus] when a picker opens. Preserves any already-captured owner across rapid
 * picker-to-picker transitions so focus is never lost. A picker without a search field
 * ([pickerHasSearchField] = false, e.g. Complexity) never takes focus at all.
 */
fun <T> onPickerOpened(
    state: PickerFocusState<T>,
    currentFocus: T?,
    pickerHasSearchField: Boolean,
): PickerFocusState<T> {
    val owner = currentFocus ?: state.saved ?: state.held
    return if (pickerHasSearchField) {
        PickerFocusState(saved = owner, held = owner)
    } else {
        PickerFocusState(saved = null, held = owner)
    }
}

/**
 * Computes what to restore immediately when a picker begins closing (before its search field leaves
 * composition). When [PickerFocusState.saved] exists and live focus moved away ([currentFocus] == null),
 * returns [PickerFocusState.saved] in [PickerCloseResult.restore] so focus transfers back in one step.
 */
fun <T> onPickerClosed(
    state: PickerFocusState<T>,
    currentFocus: T?,
): PickerCloseResult<T> {
    val target = state.saved?.takeIf { currentFocus == null }
    return PickerCloseResult(
        state = PickerFocusState(saved = null, held = target),
        restore = target,
    )
}

/**
 * Releases [PickerFocusState.held] once no picker is open and live focus has returned to the screen.
 */
fun <T> onFocusSettled(
    state: PickerFocusState<T>,
    pickerOpen: Boolean,
    hasLiveFocus: Boolean,
): PickerFocusState<T> {
    if (pickerOpen || state.held == null) return state
    return if (hasLiveFocus) state.copy(held = null) else state
}
