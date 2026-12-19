package com.uesteibar.zirkular.ui.connect

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.UnreachableException
import com.uesteibar.zirkular.connect.PairLink
import com.uesteibar.zirkular.connect.ServerUrl
import com.uesteibar.zirkular.session.SessionRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException

enum class ConnectMode { Scan, Form }

/** The Connect screen: scan the web's QR code (or open its link), or sign in with a password. */
class ConnectViewModel(private val sessions: SessionRepository) : ViewModel() {
    var mode by mutableStateOf(ConnectMode.Scan)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var serverError by mutableStateOf<String?>(null)
        private set

    /** The last QR text acted on: the same code held in view is tried once, not in a loop. */
    private var lastScan: String? = null

    fun showForm() {
        mode = ConnectMode.Form
        error = null
    }

    fun showScan() {
        mode = ConnectMode.Scan
        error = null
        serverError = null
        lastScan = null
    }

    fun onScanned(text: String) {
        if (busy || text == lastScan) return
        lastScan = text
        openLink(text)
    }

    /** Lets the code in view be tried again after an error. */
    fun scanAgain() {
        lastScan = null
        error = null
    }

    fun openLink(text: String) {
        sessions.clearSignOutReason()
        when (val parsed = PairLink.parse(text)) {
            is PairLink.Parsed.Ok -> connect(parsed.link.server) { sessions.pair(parsed.link.server, parsed.link.code) }
            is PairLink.Parsed.Invalid -> {
                mode = ConnectMode.Scan
                error = describe(parsed.problem)
            }
        }
    }

    fun login(server: String, email: String, password: String) {
        sessions.clearSignOutReason()
        val base = ServerUrl.parse(server, assumeHttp = true)
        if (base == null) {
            serverError = "Enter the address you open Zirkular at, like $EXAMPLE_SERVER."
            return
        }
        connect(base) { sessions.login(base, email.trim(), password) }
    }

    private fun connect(server: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        serverError = null
        viewModelScope.launch {
            try {
                block()
                mode = ConnectMode.Scan
                lastScan = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = describe(e, server)
            } finally {
                busy = false
            }
        }
    }

    companion object {
        const val EXAMPLE_SERVER = "https://zirkular.example.com"

        fun describe(problem: PairLink.Problem): String = when (problem) {
            PairLink.Problem.NotAPairLink ->
                "That isn't a Zirkular pairing code. On the web, open your profile and choose Connect a phone."
            PairLink.Problem.MissingServer, PairLink.Problem.BadServer ->
                "That code has no server address this phone can use. Make a new code on the web."
            PairLink.Problem.MissingCode -> "That link has no pairing code. Make a new code on the web."
        }

        fun describe(e: Exception, server: String): String = when (e) {
            is ApiException -> e.message?.let(::sentence) ?: "The server answered ${e.status}."
            is UnreachableException ->
                "Can't reach $server. Check the address, and that this phone is on the same network as the server."
            is SerializationException, is IllegalArgumentException ->
                "$server answered, but not as a Zirkular server. Check the address."
            else -> "Something went wrong: ${e.message ?: e::class.simpleName}"
        }

        /** The server writes its errors in lower case without a stop; the screen shows sentences. */
        private fun sentence(message: String): String {
            val text = message.trim().replaceFirstChar { it.uppercaseChar() }
            return if (text.endsWith('.') || text.endsWith('?') || text.endsWith('!')) text else "$text."
        }
    }
}
