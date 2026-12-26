package com.uesteibar.zirkular.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk

/** A labelled text field: a quiet fill that takes an outline while focused. */
@Composable
fun ZkTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    secret: Boolean = false,
    enabled: Boolean = true,
    error: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    focusRequester: FocusRequester? = null,
) {
    val c = Zk.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(14.dp)
    // A field that opens with a text in it takes the cursor after that text.
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    Column(modifier) {
        ZkText(label, style = Zk.type.secondary, color = c.t3, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        BasicTextField(
            value = if (field.text == value) field else field.copy(text = value),
            onValueChange = {
                field = it
                if (it.text != value) onValueChange(it.text)
            },
            modifier = Modifier
                .fillMaxWidth()
                .undoPastKeyboard()
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
            enabled = enabled,
            singleLine = true,
            textStyle = Zk.type.body.copy(color = c.t1),
            cursorBrush = SolidColor(c.t1),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            interactionSource = interaction,
            decorationBox = { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .background(c.hover, shape)
                        .border(1.dp, if (error != null) c.t2 else if (focused) c.line2 else c.hover, shape)
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) ZkText(placeholder, color = c.t4)
                    inner()
                }
            },
        )
        if (error != null) {
            ZkText(error, style = Zk.type.secondary, color = c.t2, maxLines = 3, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
        }
    }
}

/** The grey stadium search field of pickers and the search screen. With [onSubmit] the keyboard's action runs it. */
@Composable
fun ZkSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Search",
    focusRequester: FocusRequester? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions(
        capitalization = KeyboardCapitalization.Sentences,
        autoCorrectEnabled = true,
        keyboardType = KeyboardType.Text,
    ),
    onSubmit: (() -> Unit)? = null,
) {
    val c = Zk.colors
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier
            .fillMaxWidth()
            .undoPastKeyboard()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
        singleLine = true,
        textStyle = Zk.type.body.copy(color = c.t1),
        cursorBrush = SolidColor(c.t1),
        keyboardOptions = keyboardOptions,
        keyboardActions = onSubmit?.let { submit -> KeyboardActions { submit() } } ?: KeyboardActions.Default,
        decorationBox = { inner ->
            Row(
                Modifier.fillMaxWidth().height(44.dp).background(c.sel, CircleShape).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start,
            ) {
                ZkIcon(ZkIcons.Search, tint = c.t3, size = 18.dp)
                Box(Modifier.width(10.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) ZkText(placeholder, color = c.t3)
                    inner()
                }
            }
        },
    )
}
