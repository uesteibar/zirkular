package com.uesteibar.zirkular.ui.ctxmenu

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.pickers.Toaster
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Non-property context menu actions matching `web/src/ctxmenu/actions.ts`:
 * Copy link, Copy key, and immediate soft-delete with real server-backed Undo restore.
 * Property mutations are handled by ZIR-85's [com.uesteibar.zirkular.ui.pickers.PropertyActions].
 */
class CtxMenuActions(
    private val deleteIssue: suspend (String) -> WriteResult<*>,
    private val restoreIssue: suspend (String) -> WriteResult<*>,
    private val toasts: Toaster,
    private val scope: CoroutineScope,
    private val clipboard: (label: String, text: String) -> Boolean,
) {
    constructor(
        writes: ReplicaWrites,
        toasts: Toaster,
        scope: CoroutineScope,
        clipboard: (label: String, text: String) -> Boolean,
    ) : this(
        deleteIssue = { writes.deleteIssue(it) },
        restoreIssue = { writes.restoreIssue(it) },
        toasts = toasts,
        scope = scope,
        clipboard = clipboard,
    )

    fun copyLink(server: String, key: String) {
        val ok = clipboard("Link", issueLinkUrl(server, key))
        toasts.show(if (ok) LINK_COPIED else COPY_FAILED)
    }

    fun copyKey(key: String) {
        val ok = clipboard("Key", key)
        toasts.show(if (ok) KEY_COPIED else COPY_FAILED)
    }

    /**
     * Deletes [key] immediately on the server (optimistically removed from the replica at once)
     * and offers an Undo toast that sends a real `restoreIssue` write once the delete finishes.
     */
    fun deleteFromList(key: String) {
        var deleted = false
        val deleting = scope.launch {
            when (val r = deleteIssue(key)) {
                is WriteResult.Ok -> deleted = true
                is WriteResult.Refused -> toasts.show(r.message)
            }
        }
        toasts.show("$key deleted") {
            scope.launch {
                deleting.join()
                if (deleted) {
                    when (val r = restoreIssue(key)) {
                        is WriteResult.Ok -> Unit
                        is WriteResult.Refused -> toasts.show(r.message)
                    }
                }
            }
        }
    }

    companion object {
        const val LINK_COPIED = "Link copied"
        const val KEY_COPIED = "Key copied"
        const val COPY_FAILED = "Copy failed"

        fun systemClipboard(context: Context): (String, String) -> Boolean = { label, text ->
            runCatching {
                val mgr = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                mgr.setPrimaryClip(ClipData.newPlainText(label, text))
                true
            }.getOrDefault(false)
        }
    }
}
