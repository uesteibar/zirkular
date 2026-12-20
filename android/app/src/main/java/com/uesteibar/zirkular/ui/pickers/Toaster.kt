package com.uesteibar.zirkular.ui.pickers

import com.uesteibar.zirkular.ui.components.ZkToastState

/**
 * What the issue page and the property pickers need from the shell's toasts: a message, and an optional Undo that
 * the shell runs when the person taps it. Keeping it this small means the toast component behind it can change in
 * one place ([asToaster]).
 */
interface Toaster {
    fun show(message: String, undo: (() -> Unit)? = null)

    /** A message with an action of its own, named [label] (a failed save offers "Retry"). */
    fun showAction(message: String, label: String, action: () -> Unit) = show(message, action)
}

fun ZkToastState.asToaster(): Toaster = object : Toaster {
    override fun show(message: String, undo: (() -> Unit)?) =
        if (undo != null) showUndo(message, undo) else this@asToaster.show(message)

    override fun showAction(message: String, label: String, action: () -> Unit) =
        this@asToaster.show(message, actionLabel = label, onAction = action)
}
