package com.uesteibar.zirkular.ui.issue

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.undoPastKeyboard
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

/** A text longer than this many characters at once is a paste, not typing. */
private const val PASTE_MIN_CHARS = 2

/**
 * One line to type into under a list: a new sub-issue's title, a pull request link. Done sends it. [onSubmit] answers
 * with a problem line to show under the field, or null when it went in; then the row clears for the next one when
 * [keepOpen] is set and closes otherwise. An empty Done, the close button and Back close it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EntryRow(
    placeholder: String,
    onSubmit: (String) -> String?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    keepOpen: Boolean = false,
    pasteSubmits: (String) -> Boolean = { false },
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val c = Zk.colors
    var text by rememberSaveable { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BackHandler(onBack = onClose)

    fun submit(raw: String) {
        if (raw.isBlank()) return onClose()
        problem = onSubmit(raw.trim())
        if (problem == null) {
            text = ""
            if (!keepOpen) onClose()
        }
    }

    val visible = remember { BringIntoViewRequester() }
    LaunchedEffect(problem) { if (problem != null) visible.bringIntoView() }

    Column(modifier.fillMaxWidth().bringIntoViewRequester(visible).padding(start = ZkDimens.page, end = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = ZkDimens.row),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ZkIcon(ZkIcons.Plus, tint = c.t3)
            BasicTextField(
                value = text,
                onValueChange = { next ->
                    val pasted = next.length - text.length >= PASTE_MIN_CHARS
                    text = next
                    problem = null
                    if (pasted && pasteSubmits(next)) submit(next)
                },
                modifier = Modifier.weight(1f).undoPastKeyboard().focusRequester(focus),
                singleLine = true,
                textStyle = Zk.type.body.copy(color = c.t1),
                cursorBrush = SolidColor(c.t1),
                keyboardOptions = KeyboardOptions(
                    capitalization = if (keyboardType == KeyboardType.Text) KeyboardCapitalization.Sentences else KeyboardCapitalization.None,
                    keyboardType = keyboardType,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit(text) }),
                decorationBox = { inner ->
                    if (text.isEmpty()) ZkText(placeholder, color = c.t4, maxLines = 1)
                    inner()
                },
            )
            ZkIconButton(ZkIcons.X, "Cancel", onClose, look = ZkButtonLook.Plain, size = 44.dp, iconSize = 18.dp)
        }
        problem?.let { ZkText(it, Modifier.padding(start = 36.dp, bottom = 8.dp), style = Zk.type.secondary, color = c.t1) }
    }
}
