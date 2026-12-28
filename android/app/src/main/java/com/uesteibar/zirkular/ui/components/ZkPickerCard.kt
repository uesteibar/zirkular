package com.uesteibar.zirkular.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating

/**
 * A floating card near the top of the screen for choosing a value: a title, a round close
 * button, an optional search field (shown when [searchable], focused when [autoFocus]) and
 * the choices as [ZkPickerRow]s. A light scrim behind it; a tap on it or back closes the card.
 * With [onBack] the card is a step into another: an arrow by the title, and the system's back, go there instead of
 * closing it. [titleEnd] sits by the close button.
 * [footer] stays under the choices while they scroll. A tap on the scrim can do more than close: [onScrimTap].
 */
@Composable
fun ZkPickerCard(
    visible: Boolean,
    title: String,
    onDismiss: () -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    searchPlaceholder: String = "Search",
    autoFocus: Boolean = true,
    searchable: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions(
        capitalization = KeyboardCapitalization.Sentences,
        autoCorrectEnabled = true,
        keyboardType = KeyboardType.Text,
    ),
    onSubmit: (() -> Unit)? = null,
    onScrimTap: () -> Unit = onDismiss,
    listState: LazyListState = rememberLazyListState(),
    listModifier: Modifier = Modifier,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    titleEnd: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    ZkOverlay(visible, onBack ?: onDismiss) { transition ->
        val c = Zk.colors
        val p by transition.animateFloat(
            { if (targetState) spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 700f) else tween(140) },
            label = "picker",
        ) { if (it) 1f else 0f }
        val scrim = if (c.isDark) c.scrim.copy(alpha = c.scrim.alpha * 0.7f) else Color.Black.copy(alpha = 0.07f)
        val focus = remember { FocusRequester() }
        LaunchedEffect(visible) {
            // The field may not be there yet.
            if (visible && searchable && autoFocus) runCatching { focus.requestFocus() }
        }
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = p }
                    .background(scrim)
                    .then(
                        if (visible) Modifier.clickable(remember { MutableInteractionSource() }, null, onClick = onScrimTap)
                        else Modifier,
                    ),
            )
            Column(
                modifier
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .imePadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .graphicsLayer {
                        alpha = p
                        val s = lerp(0.96f, 1f, p)
                        scaleX = s
                        scaleY = s
                        translationY = (1f - p) * -12.dp.toPx()
                        transformOrigin = TransformOrigin(0.5f, 0f)
                    }
                    .fillMaxWidth()
                    .zkFloating(RoundedCornerShape(ZkDimens.cardRadius), lift = 1f, color = c.sheet)
                    .clickable(remember { MutableInteractionSource() }, null) {},
            ) {
                val beside = searchable && isRoomShort() && LocalConfiguration.current.screenWidthDp >= SIDE_BY_SIDE_WIDTH
                PickerParts(
                    beside,
                    title = { PickerTitle(title, titleEnd) { PickerWaysOut(onBack, onDismiss, it) } },
                    close = { PickerWaysOut(onBack, onDismiss) },
                    search = {
                        if (searchable) {
                            ZkSearchField(
                                query,
                                onQueryChange,
                                Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                searchPlaceholder,
                                focus,
                                keyboardOptions = keyboardOptions,
                                onSubmit = onSubmit,
                            )
                        } else {
                            Spacer(Modifier.height(8.dp))
                        }
                    },
                    list = {
                        LazyColumn(
                            Modifier.fillMaxWidth().padding(bottom = if (beside) 0.dp else 8.dp).then(listModifier),
                            state = listState,
                            content = content,
                        )
                    },
                    footer = { PickerFooter(titleEnd.takeIf { beside }, footer) },
                )
            }
        }
    }
}

/** The title between the ways out: the arrow back goes before it, and what is [end] sits by the close button. */
@Composable
private fun PickerTitle(title: String, end: (@Composable () -> Unit)?, waysOut: @Composable (between: @Composable RowScope.() -> Unit) -> Unit) =
    Box(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp)) {
        waysOut {
            ZkText(title, Modifier.weight(1f), style = Zk.type.heading)
            if (end != null) {
                end()
                Spacer(Modifier.width(8.dp))
            }
        }
    }

@Composable
private fun PickerWaysOut(onBack: (() -> Unit)?, onDismiss: () -> Unit, between: @Composable RowScope.() -> Unit = {}) =
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) ZkIconButton(ZkIcons.ArrowLeft, "Back", onBack, Modifier.offset(x = (-8).dp), look = ZkButtonLook.Plain, size = 36.dp)
        between()
        ZkIconButton(ZkIcons.X, "Close", onDismiss, look = ZkButtonLook.Filled)
    }

/** Without room for a title, what sits at its end goes over the footer. */
@Composable
private fun PickerFooter(titleEnd: (@Composable () -> Unit)?, footer: (@Composable ColumnScope.() -> Unit)?) = Column {
    if (titleEnd != null) Box(Modifier.padding(horizontal = 12.dp)) { titleEnd() }
    footer?.invoke(this)
}

/** Narrower than this, the field and the choices do not fit next to each other. */
private const val SIDE_BY_SIDE_WIDTH = 480

/** The share of a card that the search field takes when the choices are next to it. */
private const val SIDE_FRACTION = 0.4f

/**
 * The parts of a picker, one under the other. With [beside], the search field and close button go to the left of
 * the choices and the title is left out, so rows still show in what little height there is. The parts are only
 * placed differently: the field stays the same one, and its keyboard stays up.
 */
@Composable
private fun PickerParts(
    beside: Boolean,
    title: @Composable () -> Unit,
    close: @Composable () -> Unit,
    search: @Composable () -> Unit,
    list: @Composable () -> Unit,
    footer: @Composable () -> Unit,
) {
    Layout(listOf(title, close, search, list, footer)) { (titles, closes, searches, lists, footers), constraints ->
        val width = constraints.maxWidth
        var room = constraints.maxHeight
        fun Measurable.within(across: Int, down: Int = room) = measure(Constraints(maxWidth = across, maxHeight = down))
        if (beside) {
            val side = (width * SIDE_FRACTION).toInt()
            val x = closes.first().within(side)
            val field = searches.first().within(side - x.width)
            val under = footers.first().within(side, room - field.height)
            val rows = lists.first().within(width - side)
            layout(width, constraints.constrainHeight(maxOf(field.height + under.height, rows.height))) {
                field.place(0, 0)
                x.place(side - x.width, (field.height - x.height) / 2)
                under.place(0, field.height)
                rows.place(side, 0)
            }
        } else {
            val parts = listOf(titles, searches, footers).map { part -> part.first().within(width).also { room -= it.height } }
            val (head, field, under) = parts
            val rows = lists.first().within(width)
            layout(width, constraints.constrainHeight(parts.sumOf { it.height } + rows.height)) {
                head.place(0, 0)
                field.place(0, head.height)
                rows.place(0, head.height + field.height)
                under.place(0, head.height + field.height + rows.height)
            }
        }
    }
}

private val LeadingSize = 20.dp

/**
 * One choice in a [ZkPickerCard]: a leading icon (or [leading]), a label with a quiet word after it ([trailing]), and
 * a check when [selected]. With [chevron] it leads to more choices.
 */
@Composable
fun ZkPickerRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    icon: ImageVector? = null,
    leadingSize: Dp = LeadingSize,
    trailing: String? = null,
    chevron: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
) {
    val c = Zk.colors
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .height(ZkDimens.pickerRow)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            leading != null -> Box(Modifier.size(leadingSize), contentAlignment = Alignment.Center) { leading() }
            icon != null -> ZkIcon(icon, tint = c.t2)
        }
        if (leading != null || icon != null) Spacer(Modifier.width(12.dp))
        ZkText(label, Modifier.weight(1f))
        if (trailing != null) ZkText(trailing, Modifier.padding(horizontal = 8.dp), style = Zk.type.secondary, color = c.t3)
        if (chevron) ZkIcon(ZkIcons.ChevronRight, tint = c.t3, size = 16.dp)
        if (selected) ZkIcon(ZkIcons.Check, tint = c.t1, size = 18.dp)
    }
}

private val CheckboxSize = 18.dp

/**
 * One of several choices in a [ZkPickerCard] that takes many: a picture, a label with an optional line under it
 * ([detail]) or a word at its end ([trailing]), and a checkbox.
 */
@Composable
fun ZkPickerCheckRow(
    label: String,
    checked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    trailing: String? = null,
    leadingSize: Dp = LeadingSize,
    leading: @Composable () -> Unit,
) {
    val c = Zk.colors
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .heightIn(min = ZkDimens.pickerRow)
            .clip(RoundedCornerShape(14.dp))
            .toggleable(checked, role = Role.Checkbox) { onClick() }
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(leadingSize), contentAlignment = Alignment.Center) { leading() }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            ZkText(label)
            if (detail != null) ZkText(detail, style = Zk.type.secondary, color = c.t3)
        }
        if (trailing != null) ZkText(trailing, style = Zk.type.secondary, color = c.t4)
        Spacer(Modifier.width(12.dp))
        val shape = RoundedCornerShape(5.dp)
        Box(
            Modifier
                .size(CheckboxSize)
                .clip(shape)
                .background(if (checked) c.ink else c.sheet)
                .border(1.5.dp, if (checked) c.ink else c.t4, shape),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) ZkIcon(ZkIcons.Check, tint = c.bg, size = 14.dp)
        }
    }
}
