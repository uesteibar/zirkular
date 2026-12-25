package com.uesteibar.zirkular.ui.pickers

import com.uesteibar.zirkular.ui.components.ZkToastState

/**
 * What the issue page and the property pickers need from the shell's toasts: a message, and an optional Undo that
 * the shell runs when the person taps it. Keeping it this small means the toast component behind it can change in
 * one place ([asToaster]).
 */
interface Toaster {
    fun show(message: String, undo: (() -> Unit)? = null)

    /** A message with Undo, for a change not confirmed yet: returns what takes it away if the change fails. */
    fun offer(message: String, undo: () -> Unit): () -> Unit {
        show(message, undo)
        return {}
    }

    /** Takes away the message named [key]. */
    fun dismiss(key: String) {}

    /**
     * A message with an action of its own, named [label] (a failed save offers "Retry"). A newer one with the same
     * [key] takes its place.
     */
    fun showAction(message: String, label: String, key: String? = null, action: () -> Unit) = show(message, action)
}

/** Equal for the same toasts, so what a screen remembers with it survives a redraw. */
fun ZkToastState.asToaster(): Toaster = ToastStateToaster(this)

private data class ToastStateToaster(private val toasts: ZkToastState) : Toaster {
    override fun show(message: String, undo: (() -> Unit)?) {
        if (undo != null) toasts.showUndo(message, onUndo = undo) else toasts.show(message)
    }

    override fun dismiss(key: String) {
        toasts.dismissKey(key)
    }

    override fun offer(message: String, undo: () -> Unit) = toasts.showUndo(message, onUndo = undo)

    override fun showAction(message: String, label: String, key: String?, action: () -> Unit) {
        toasts.show(message, actionLabel = label, onAction = action, key = key)
    }
}
