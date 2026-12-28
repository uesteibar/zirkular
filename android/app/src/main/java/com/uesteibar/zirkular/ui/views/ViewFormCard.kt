package com.uesteibar.zirkular.ui.views

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.BasicText
import com.uesteibar.zirkular.replica.FilterField
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ViewFilter
import com.uesteibar.zirkular.replica.fieldOf
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkOverlay
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTextField
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.components.isRoomShort
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.ZkLift
import com.uesteibar.zirkular.ui.theme.zkFloating

/** What the form does with what is typed and picked in it. */
class ViewFormEvents(
    val onName: (String) -> Unit,
    val onAddFilter: () -> Unit,
    val onOpenValues: (FilterField) -> Unit,
    val onRemove: (ViewFilter) -> Unit,
    val onSave: () -> Unit,
    val onCancel: () -> Unit,
)

/** What the form shows besides what is in it. */
class ViewFormFacts(
    val replica: Replica,
    val filters: List<ViewFilter>,
    /** How many issues the view holds now. */
    val issueCount: Int,
    val refused: String?,
    val error: String?,
    val busy: Boolean,
)

/**
 * The form of a view, [form] while it is open: a card above the keyboard, over the list its filters change. [name] has
 * the keyboard, also again after the filter menu took it.
 */
@Composable
fun ViewFormCard(form: ViewForm?, facts: ViewFormFacts, name: FocusRequester, on: ViewFormEvents) {
    // The card leaves with what it had.
    var last by remember { mutableStateOf(form) }
    if (form != null) last = form
    val shown = last ?: return
    ZkOverlay(form != null, on.onCancel) { transition ->
        val p by transition.animateFloat(
            { if (targetState) spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 600f) else tween(160) },
            label = "viewForm",
        ) { if (it) 1f else 0f }
        LaunchedEffect(Unit) { runCatching { name.requestFocus() } }
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = p }.background(Zk.colors.scrim)
                    .clickable(remember { MutableInteractionSource() }, null, onClick = on.onCancel),
            )
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .imePadding()
                    .padding(12.dp)
                    .graphicsLayer {
                        alpha = p
                        translationY = (1f - p) * 24.dp.toPx()
                    }
                    .fillMaxWidth()
                    .zkFloating(RoundedCornerShape(ZkDimens.cardRadius), lift = ZkLift.Card)
                    .clickable(remember { MutableInteractionSource() }, null) {},
            ) {
                FormBody(shown, facts, name, on)
            }
        }
    }
}

/** With little room, a phone on its side with the keyboard up, the buttons go next to the name. */
@Composable
private fun FormBody(form: ViewForm, facts: ViewFormFacts, name: FocusRequester, on: ViewFormEvents) {
    val short = isRoomShort()
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = if (short) 10.dp else 20.dp, bottom = if (short) 6.dp else 16.dp)) {
        if (!short) {
            ZkText(if (form.viewId == null) "New view" else "Edit view", style = Zk.type.heading)
            Spacer(Modifier.height(12.dp))
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NameField(form, facts, name, on, Modifier.weight(1f))
            if (short) FormButtons(form, facts, on)
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            ZkWriteDisabledNote(facts.refused, Modifier.padding(top = 10.dp))
            FormFilters(facts, on)
        }
        if (!short) {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FormButtons(form, facts, on, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun NameField(form: ViewForm, facts: ViewFormFacts, focus: FocusRequester, on: ViewFormEvents, modifier: Modifier) {
    ZkTextField(
        value = form.name,
        onValueChange = on.onName,
        label = "View name",
        modifier = modifier,
        placeholder = "View name",
        error = facts.error,
        focusRequester = focus,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { on.onSave() }),
    )
}

@Composable
private fun FormButtons(form: ViewForm, facts: ViewFormFacts, on: ViewFormEvents, modifier: Modifier = Modifier) {
    ZkButton("Cancel", on.onCancel, modifier, kind = ZkButtonKind.Secondary)
    ZkButton(if (form.viewId == null) "Create view" else "Save view", on.onSave, modifier, enabled = form.isReady && facts.refused == null, busy = facts.busy)
}

@Composable
private fun FormFilters(facts: ViewFormFacts, on: ViewFormEvents) {
    val c = Zk.colors
    ZkText("Filters", Modifier.padding(start = 4.dp, top = 14.dp, bottom = 2.dp), style = Zk.type.secondary, color = c.t3)
    facts.filters.forEach { filter ->
        FormRow(filterIcon(fieldOf(filter)), onClick = { fieldOf(filter)?.let(on.onOpenValues) }) {
            FilterSentence(facts.replica, filter, Modifier.weight(1f))
            ZkIconButton(ZkIcons.X, "Remove ${fieldLabel(filter)} filter", { on.onRemove(filter) }, look = ZkButtonLook.Plain, size = 40.dp, iconSize = 14.dp, tint = c.t3)
        }
    }
    FormRow(ZkIcons.Plus, on.onAddFilter) { ZkText("Add filter", color = c.t2) }
    val issues = if (facts.issueCount == 1) "1 issue" else "${facts.issueCount} issues"
    ZkText(
        "Also keeps the layout and grouping. $issues now.",
        Modifier.padding(start = 4.dp, top = 6.dp),
        style = Zk.type.secondary,
        color = c.t3,
        maxLines = 2,
    )
}

@Composable
private fun FormRow(icon: ImageVector, onClick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 44.dp)
        .padding(start = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    ZkIcon(icon, tint = Zk.colors.t2, size = 18.dp)
    Spacer(Modifier.width(12.dp))
    content()
}

/** "Label is not design", with the middle quieter than its ends. */
@Composable
private fun FilterSentence(replica: Replica, filter: ViewFilter, modifier: Modifier) {
    val c = Zk.colors
    BasicText(
        buildAnnotatedString {
            append(fieldLabel(filter))
            withStyle(SpanStyle(color = c.t3)) { append(" ${opWords(filter)} ") }
            append(valueWords(replica, filter))
        },
        modifier,
        style = Zk.type.body.copy(color = c.t1),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
