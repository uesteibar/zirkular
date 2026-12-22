package com.uesteibar.zirkular.ui.shell

import com.uesteibar.zirkular.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Takes the links that open the app. One into another workspace opens that workspace first, so the
 * shell only ever sees a link into the workspace it shows. The latest link wins.
 */
class LinkDesk(
    private val session: StateFlow<SessionState>,
    /** False when the reader is not in the workspace with that slug. */
    private val openWorkspace: suspend (slug: String) -> Boolean,
    scope: CoroutineScope,
) {
    private val links = Channel<AppLink>(Channel.CONFLATED)
    private val _pending = MutableStateFlow<AppLink?>(null)

    /** The link the shell has to open now. */
    val pending: StateFlow<AppLink?> = _pending.asStateFlow()

    init {
        scope.launch {
            links.consumeAsFlow().collectLatest { link ->
                session.first { it is SessionState.SignedIn }
                val slug = link.workspace
                _pending.value =
                    if (slug == null || openWorkspace(slug)) link else AppLink(null, LinkTarget.NotAMember(slug))
            }
        }
    }

    fun open(link: AppLink) {
        links.trySend(link)
    }

    /** The shell opened it. */
    fun taken() {
        _pending.value = null
    }
}
