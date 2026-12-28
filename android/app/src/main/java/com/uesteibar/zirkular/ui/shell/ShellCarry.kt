package com.uesteibar.zirkular.ui.shell

import com.uesteibar.zirkular.ui.drafts.KeptDrafts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.uesteibar.zirkular.session.DeletedWorkspace
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.components.rememberZkToastState
import com.uesteibar.zirkular.ui.inbox.InboxSegment
import kotlinx.coroutines.CoroutineScope

/**
 * What outlives a switch of workspace. The rest of the [Shell] starts afresh, as its pages belong to the
 * workspace that was left; a write on its way, and the Undo on the toast, still go to that one.
 */
@Stable
class ShellCarry(val toasts: ZkToastState, val writeScope: CoroutineScope) {
    /** The root page last on screen, which the next workspace opens on. */
    var place: Place = Place.start

    /** The workspace a shell showed last. Null as the app starts, so that only a switch restores a view. */
    var shownWorkspace: String? = null

    /** What was being written and has not reached the server. */
    val drafts = KeptDrafts()

    /** The side of the Inbox last on screen. */
    var segment: InboxSegment = InboxSegment.Decisions

    /** What to say when the next workspace opens, in place of where the phone is now. */
    var arrival: String? = null

    /** The deleted workspace whose Undo was on the toast already: once for each start of the app is enough. */
    var offered: DeletedWorkspace? = null
}

@Composable
fun rememberShellCarry(): ShellCarry {
    val toasts = rememberZkToastState()
    val writeScope = rememberCoroutineScope()
    return remember { ShellCarry(toasts, writeScope) }
}
