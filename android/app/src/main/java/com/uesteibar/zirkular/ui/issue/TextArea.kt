package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.undoPastKeyboard
import com.uesteibar.zirkular.ui.theme.Zk

/**
 * A plain multi-line text field for Markdown typed as it is: the description editor and the comment bar.
 * The rich editor of ZIR-86 replaces it behind the same call.
 */
@Composable
fun PlainTextArea(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
    focusRequester: FocusRequester? = null,
) {
    val c = Zk.colors
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.undoPastKeyboard().then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
        enabled = enabled,
        textStyle = Zk.type.body.copy(color = c.t1),
        cursorBrush = SolidColor(c.t1),
        minLines = minLines,
        maxLines = maxLines,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) ZkText(placeholder, color = c.t4, maxLines = 1)
                inner()
            }
        },
    )
}
