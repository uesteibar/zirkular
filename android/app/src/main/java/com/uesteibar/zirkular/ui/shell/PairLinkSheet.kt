package com.uesteibar.zirkular.ui.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.connect.ServerUrl
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet

/** Asks, or says, what a pairing link opened while signed in will do. See [PairLinkViewModel]. */
@Composable
fun PairLinkSheet(vm: PairLinkViewModel) {
    val prompt = vm.prompt
    // The last prompt stays on the card while it slides away.
    var shown by remember { mutableStateOf(prompt) }
    if (prompt != null) shown = prompt
    when (val p = shown) {
        is LinkPrompt.Confirm -> ZkConfirmSheet(
            visible = prompt != null,
            title = if (p.member != null) "Connect as ${p.member}?" else "Connect to ${ServerUrl.display(p.server)} as a new device?",
            message = if (p.currentMember != null) {
                "This signs ${p.currentMember} out of this phone."
            } else {
                "This signs this phone out of ${ServerUrl.display(p.current)}."
            },
            confirmLabel = "Connect",
            onConfirm = vm::connect,
            onDismiss = vm::dismiss,
            busy = p.busy,
        )
        LinkPrompt.AlreadyConnected -> ZkConfirmSheet(
            visible = prompt != null,
            title = "This phone is already connected",
            onDismiss = vm::dismiss,
            dismissLabel = OK,
        )
        is LinkPrompt.Failed -> ZkConfirmSheet(
            visible = prompt != null,
            title = "Couldn't connect",
            message = p.message,
            onDismiss = vm::dismiss,
            dismissLabel = OK,
        )
        null -> Unit
    }
}

private const val OK = "OK"
