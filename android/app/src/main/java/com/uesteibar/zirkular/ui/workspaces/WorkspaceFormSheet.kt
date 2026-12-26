package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkSendButton
import com.uesteibar.zirkular.ui.components.ZkSheet
import com.uesteibar.zirkular.ui.components.ZkSheetBody
import com.uesteibar.zirkular.ui.components.ZkSheetHeader
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTextField
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.components.isRoomShort
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The name and address of a workspace: a new one, or [editing]. The address of a new one follows its
 * name until it is typed by hand.
 */
@Composable
fun WorkspaceFormSheet(
    visible: Boolean,
    editing: Workspace?,
    /** The site's address, which the slug comes after. */
    host: String,
    writeRefusedReason: String?,
    scope: CoroutineScope,
    /** Answers with the server's refusal, or null once it is done. */
    onSubmit: suspend (name: String, slug: String) -> String?,
    onDismiss: () -> Unit,
    addressFirst: Boolean = false,
) {
    var name by rememberSaveable(visible) { mutableStateOf(editing?.name.orEmpty()) }
    var typedSlug by rememberSaveable(visible) { mutableStateOf(editing?.slug) }
    var busy by remember(visible) { mutableStateOf(false) }
    var refusal by remember(visible) { mutableStateOf<String?>(null) }
    val firstFocus = remember { FocusRequester() }

    val slug = typedSlug ?: suggestSlug(name)
    val moved = slug != editing?.slug
    val problem = refusal ?: if (slug.isNotEmpty() && moved) slugProblem(slug) else null
    val changed = moved || name.trim() != editing?.name
    val canWrite = writeRefusedReason == null
    val ready = canWrite && !busy && changed && name.isNotBlank() && (!moved || slugProblem(slug) == null)
    val action = if (editing == null) "Create workspace" else "Save"

    fun submit() {
        if (!ready) return
        busy = true
        refusal = null
        scope.launch {
            refusal = onSubmit(name.trim(), slug)
            busy = false
            if (refusal == null) onDismiss()
        }
    }

    ZkSheet(
        visible = visible,
        onDismiss = { if (!busy) onDismiss() },
        header = {
            ZkSheetHeader(
                onClose = { if (!busy) onDismiss() },
                center = { ZkText(if (editing == null) "Create a workspace" else "Name and address", style = Zk.type.heading) },
                action = { ZkSendButton(onClick = ::submit, enabled = ready, label = action) },
            )
        },
        // It repeats the header's button, so a short screen does without it.
        footer = if (isRoomShort()) null else {
            { ZkButton(action, onClick = ::submit, modifier = Modifier.fillMaxWidth(), enabled = ready, busy = busy) }
        },
    ) {
        LaunchedEffect(visible) {
            if (visible) runCatching { firstFocus.requestFocus() }
        }
        ZkSheetBody(Modifier.verticalScroll(rememberScrollState())) {
            ZkWriteDisabledNote(writeRefusedReason, Modifier.padding(bottom = 12.dp))
            ZkTextField(
                value = name,
                onValueChange = {
                    name = it
                    refusal = null
                },
                label = "Name",
                placeholder = "Workspace name",
                enabled = canWrite && !busy,
                focusRequester = firstFocus.takeUnless { addressFirst },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
            )
            Spacer(Modifier.height(16.dp))
            ZkTextField(
                value = slug,
                onValueChange = {
                    typedSlug = cleanSlug(it)
                    refusal = null
                },
                label = "Address",
                placeholder = "my-home",
                enabled = canWrite && !busy,
                error = problem,
                focusRequester = firstFocus.takeIf { addressFirst },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            if (problem == null) {
                val at = if (slug.isEmpty()) null else "$host/$slug"
                val note = when {
                    editing == null -> "It has its own projects, labels and members. You can change the address later."
                    moved -> "Links that start with /${editing.slug} will stop working."
                    else -> null
                }
                ZkText(
                    listOfNotNull(at, note).joinToString("\n"),
                    Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp),
                    style = Zk.type.secondary,
                    color = Zk.colors.t3,
                    maxLines = 4,
                )
            }
        }
    }
}
