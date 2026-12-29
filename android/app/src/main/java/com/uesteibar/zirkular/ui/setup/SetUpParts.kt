package com.uesteibar.zirkular.ui.setup

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.undoPastKeyboard
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.members.MemberIcons
import com.uesteibar.zirkular.ui.theme.Zk

private val BoxShape = RoundedCornerShape(18.dp)
private const val PULSE_MS = 800

/** A paragraph of a step, with some of its words [strong]. */
@Composable
internal fun Words(text: String, modifier: Modifier = Modifier, strong: String? = null, style: TextStyle = Zk.type.body, color: Color = Zk.colors.t2) {
    val at = strong?.let(text::indexOf) ?: -1
    val said = buildAnnotatedString {
        append(text)
        if (at >= 0) addStyle(SpanStyle(color = Zk.colors.t1, fontWeight = FontWeight.SemiBold), at, at + strong.orEmpty().length)
    }
    BasicText(said, modifier, style = style.copy(color = color))
}

@Composable
internal fun Fine(text: String, modifier: Modifier = Modifier) = Words(text, modifier.padding(top = 14.dp), style = Zk.type.secondary, color = Zk.colors.t3)

/** Somebody else does something now. */
@Composable
internal fun Wait(text: String, modifier: Modifier = Modifier) {
    val pulse by rememberInfiniteTransition(label = "wait").animateFloat(1f, 0.2f, infiniteRepeatable(tween(PULSE_MS), RepeatMode.Reverse), label = "dot")
    Row(modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(10.dp)) {
        Box(Modifier.padding(top = 7.dp).size(8.dp).graphicsLayer { alpha = pulse }.clip(CircleShape).background(Zk.colors.ink))
        Words(text, style = Zk.type.body.copy(fontSize = 15.sp))
    }
}

/** A line for the agent's chat, and the two ways to get it there. Without a [line] yet it says [making]. */
@Composable
internal fun LineToSend(line: String?, onShare: (String) -> Unit, onCopy: (String) -> Unit, making: String = "") {
    Column(Modifier.padding(top = 16.dp)) {
        Box(Modifier.fillMaxWidth().clip(BoxShape).background(Zk.colors.hover).padding(horizontal = 16.dp, vertical = 14.dp)) {
            Words(line ?: making, style = Zk.type.mono.copy(lineHeight = 19.sp), color = if (line != null) Zk.colors.t1 else Zk.colors.t3)
        }
        Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(10.dp)) {
            ZkButton("Share", { line?.let(onShare) }, Modifier.weight(1f), icon = MemberIcons.Share2, enabled = line != null)
            ZkButton("Copy", { line?.let(onCopy) }, kind = ZkButtonKind.Secondary, icon = ZkIcons.Copy, enabled = line != null)
        }
    }
}

/** One line of text, sent by the keyboard, and with [onAdd] by the plus at its end. */
@Composable
internal fun StepField(value: String, onValueChange: (String) -> Unit, label: String, onSend: () -> Unit, modifier: Modifier = Modifier, placeholder: String = "", onAdd: (() -> Unit)? = null) {
    val c = Zk.colors
    val interaction = remember { MutableInteractionSource() }
    val isFocused by interaction.collectIsFocusedAsState()
    BasicTextField(
        value,
        onValueChange,
        modifier.fillMaxWidth().undoPastKeyboard().semantics { contentDescription = label },
        singleLine = true,
        textStyle = Zk.type.body.copy(color = c.t1),
        cursorBrush = SolidColor(c.t1),
        interactionSource = interaction,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        // Without the default action the keyboard stays, for the next one.
        keyboardActions = KeyboardActions { onSend() },
        decorationBox = { inner ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(BoxShape)
                    .then(if (isFocused) Modifier.background(c.surface).border(1.5.dp, c.ink, BoxShape) else Modifier.background(c.hover))
                    .padding(start = 16.dp, end = if (onAdd != null) 2.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) ZkText(placeholder, color = c.t3)
                    inner()
                }
                if (onAdd != null) ZkIconButton(ZkIcons.Plus, "Add", onAdd, look = ZkButtonLook.Plain, tint = c.t2)
            }
        },
    )
}
