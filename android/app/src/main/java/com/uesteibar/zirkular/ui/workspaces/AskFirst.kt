package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Asks before [act] takes work away or somewhere else. [about] is what it is about, null while nothing is
 * asked. A refusal from [act] stays in the sheet, for the reader to act on.
 */
@Composable
internal fun <T : Any> AskFirst(
    about: T?,
    title: (T) -> String,
    message: (T) -> String,
    confirmLabel: (T) -> String,
    scope: CoroutineScope,
    act: suspend (T) -> String?,
    onDone: () -> Unit,
    onDismiss: () -> Unit,
    warnings: List<String> = emptyList(),
    /** What it takes away is not known yet: the button waits. */
    notReady: Boolean = false,
    problem: String? = null,
) {
    // What the sheet says while it goes away.
    var asked by remember { mutableStateOf(about) }
    if (about != null) asked = about
    var busy by remember(about) { mutableStateOf(false) }
    var refusal by remember(about) { mutableStateOf<String?>(null) }
    val on = asked ?: return
    ZkConfirmSheet(
        visible = about != null,
        title = title(on),
        message = message(on),
        warnings = warnings,
        problem = refusal ?: problem,
        confirmLabel = confirmLabel(on),
        enabled = !notReady,
        busy = busy,
        onConfirm = {
            busy = true
            refusal = null
            scope.launch {
                refusal = act(on)
                busy = false
                if (refusal == null) onDone()
            }
        },
        onDismiss = onDismiss,
    )
}
