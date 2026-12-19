package com.uesteibar.zirkular.ui.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.uesteibar.zirkular.api.DeviceSession
import com.uesteibar.zirkular.connect.PairLink
import com.uesteibar.zirkular.session.SessionRepository
import com.uesteibar.zirkular.ui.connect.ConnectViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What the phone asks or says about a pairing link opened while it is signed in. */
sealed interface LinkPrompt {
    /**
     * Connect to [server] as a new device, signing out of [current]? Both are base URLs. On the
     * same server, the names of the [member] the link signs in as and of the [currentMember].
     */
    data class Confirm(
        val server: String,
        val current: String,
        val member: String? = null,
        val currentMember: String? = null,
        val busy: Boolean = false,
    ) : LinkPrompt

    /** The link's code is for the server and member this phone is already signed in as. */
    data object AlreadyConnected : LinkPrompt

    /** The link could not be used: it is not a pairing link, or the server refused its code. */
    data class Failed(val message: String) : LinkPrompt
}

/**
 * A pairing link opened while the phone is signed in. It never switches silently: a link to
 * another server, or for another member of this one, asks first; a link for the session the
 * phone already has only says so. The server tells whom a code is for only by redeeming it,
 * so a link to the same server is redeemed first, and its token revoked if it goes unused.
 */
class PairLinkViewModel(private val sessions: SessionRepository) : ViewModel() {
    var prompt by mutableStateOf<LinkPrompt?>(null)
        private set

    private var link: PairLink? = null

    /** The session a same-server link's code was traded for, until Connect or Cancel. */
    private var pending: DeviceSession? = null
    private var job: Job? = null

    fun open(text: String) {
        val current = sessions.session() ?: return
        if (job?.isActive == true) return
        dismiss()
        when (val parsed = PairLink.parse(text)) {
            is PairLink.Parsed.Invalid -> prompt = LinkPrompt.Failed(ConnectViewModel.describe(parsed.problem))
            is PairLink.Parsed.Ok -> {
                val target = parsed.link
                link = target
                if (!target.server.equals(current.server, ignoreCase = true)) {
                    prompt = LinkPrompt.Confirm(target.server, current.server)
                    return
                }
                attempt(target.server) {
                    val device = sessions.redeem(target.server, target.code)
                    if (device.member.id == current.member.id) {
                        sessions.revoke(device.credentials)
                        prompt = LinkPrompt.AlreadyConnected
                    } else {
                        pending = device
                        prompt = LinkPrompt.Confirm(target.server, current.server, device.member.name, current.member.name)
                    }
                }
            }
        }
    }

    fun connect() {
        val confirm = prompt as? LinkPrompt.Confirm ?: return
        val target = link ?: return
        if (confirm.busy) return
        prompt = confirm.copy(busy = true)
        attempt(target.server) {
            val device = pending ?: sessions.redeem(target.server, target.code)
            pending = null
            link = null
            sessions.switchTo(device)
            prompt = null
        }
    }

    /** Cancel, or OK: the phone stays as it is, and a token redeemed for nothing is revoked. */
    fun dismiss() {
        if (job?.isActive == true) return
        pending?.let { sessions.revoke(it.credentials) }
        pending = null
        link = null
        prompt = null
    }

    private fun attempt(server: String, block: suspend () -> Unit) {
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                link = null
                prompt = LinkPrompt.Failed(ConnectViewModel.describe(e, server))
            }
        }
    }
}
