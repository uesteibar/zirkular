package com.uesteibar.zirkular.ui.components

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating
import kotlin.coroutines.cancellation.CancellationException

/** One destination of the bottom pill. */
data class ZkPillTab(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val badgeCount: Int = 0,
    val badgeDot: Boolean = false,
)

private const val TABS = 4
private const val SLOTS = TABS + 1
private val PillPadding = 4.dp
private val PillMaxWidth = ZkDimens.pillSlot * SLOTS + PillPadding * 2
/** What stays free beside the bar on a narrow phone. */
private val BarMargin = 12.dp
private val SlotHeight = 46.dp
private val MenuTopGap = 8.dp
private val CardShape = RoundedCornerShape(ZkDimens.cardRadius)

/**
 * The bottom navigation, after Linear's: a floating pill with four tabs and a menu slot, and
 * a round search button beside it. The slots share the width that a narrow phone has. Tapping the menu slot grows the pill upward into a card
 * holding [menu] (rows of [ZkMenuRow] under a [ZkMenuHeader]); a tap outside, back, or a
 * choice shrinks it back. Fills the screen so it can catch that outside tap; put it over the
 * page content.
 *
 * @param selectedKey the tab that is showing, or null when a menu page or search is.
 * @param menuIcon the icon of the menu page that is showing, if one is: the menu slot then
 *   shows it, selected, beside the up-down chevrons.
 * @param getStarted the menu has steps for the person to take: the same one dot on the menu slot.
 * @param update the newer version of the app that the menu offers: the same dot.
 * @param newElsewhere another workspace has something new: a dot on the menu slot says so, and
 *   the menu says where.
 */
@Composable
fun ZkNavBar(
    tabs: List<ZkPillTab>,
    selectedKey: String?,
    onSelect: (ZkPillTab) -> Unit,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    searchSelected: Boolean = false,
    menuIcon: ImageVector? = null,
    newElsewhere: Boolean = false,
    getStarted: Boolean = false,
    update: String? = null,
    menu: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier.fillMaxSize()) {
        if (menuOpen) {
            Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { onMenuOpenChange(false) })
        }
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = BarMargin)
                .padding(bottom = ZkDimens.pillLift),
            verticalAlignment = Alignment.Bottom,
        ) {
            ZkBottomPill(tabs, selectedKey, onSelect, menuOpen, onMenuOpenChange, Modifier.weight(1f, fill = false), menuIcon = menuIcon, newElsewhere = newElsewhere, getStarted = getStarted, update = update, menu = menu)
            Spacer(Modifier.width(ZkDimens.pillGap))
            ZkSearchButton(onSearch, selected = searchSelected)
        }
    }
}

/** The pill alone, with its menu. Most screens want [ZkNavBar]. */
@Composable
fun ZkBottomPill(
    tabs: List<ZkPillTab>,
    selectedKey: String?,
    onSelect: (ZkPillTab) -> Unit,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    menuIcon: ImageVector? = null,
    newElsewhere: Boolean = false,
    getStarted: Boolean = false,
    update: String? = null,
    menu: @Composable ColumnScope.() -> Unit,
) {
    require(tabs.size == TABS) { "the pill holds $TABS tabs and the menu" }
    val morph = remember { Animatable(if (menuOpen) 1f else 0f) }
    LaunchedEffect(menuOpen) {
        morph.animateTo(
            if (menuOpen) 1f else 0f,
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = if (menuOpen) 520f else 700f),
        )
    }
    PredictiveBackHandler(enabled = menuOpen) { events ->
        try {
            events.collect { morph.snapTo(1f - it.progress * 0.25f) }
            onMenuOpenChange(false)
        } catch (e: CancellationException) {
            morph.animateTo(1f)
            throw e
        }
    }
    val p = morph.value
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val statusBar = WindowInsets.statusBars.getTop(LocalDensity.current)
    Layout(
        modifier = modifier
            .widthIn(max = PillMaxWidth)
            .fillMaxWidth()
            .zkFloating(CardShape, lift = p),
        content = {
            PillTabs(
                tabs, selectedKey, menuIcon, menuSlotLabel(newElsewhere, getStarted, update), enabled = !menuOpen,
                onSelect = onSelect, onMenu = { onMenuOpenChange(true) },
                modifier = Modifier.graphicsLayer { alpha = (1f - p / 0.45f).coerceIn(0f, 1f) },
            )
            if (p > 0f || menuOpen) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            alpha = ((p - 0.25f) / 0.75f).coerceIn(0f, 1f)
                            translationY = (1f - p) * 12.dp.toPx()
                        }
                        .verticalScroll(rememberScrollState())
                        .padding(top = 6.dp, bottom = 12.dp),
                    content = menu,
                )
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val pillHeight = ZkDimens.pill.roundToPx()
        val pill = measurables[0].measure(Constraints.fixed(width, pillHeight))
        // The menu grows with the member's workspaces: past the room above the bar it scrolls.
        val room = (minOf(constraints.maxHeight, windowHeight) - statusBar - MenuTopGap.roundToPx()).coerceAtLeast(pillHeight)
        val card = measurables.getOrNull(1)?.measure(Constraints(minWidth = width, maxWidth = width, maxHeight = room))
        val height = if (card == null) pillHeight else lerp(pillHeight.toFloat(), maxOf(pillHeight, card.height).toFloat(), p).toInt()
        layout(width, height) {
            pill.place(0, height - pillHeight)
            card?.place(0, 0)
        }
    }
}

@Composable
private fun PillTabs(
    tabs: List<ZkPillTab>,
    selectedKey: String?,
    menuIcon: ImageVector?,
    menuLabel: String,
    enabled: Boolean,
    onSelect: (ZkPillTab) -> Unit,
    onMenu: () -> Unit,
    modifier: Modifier,
) {
    val c = Zk.colors
    val index = tabs.indexOfFirst { it.key == selectedKey }.takeIf { it >= 0 } ?: if (menuIcon != null) TABS else -1
    val motion = spring<Dp>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
    val shown by animateFloatAsState(if (index >= 0) 1f else 0f, label = "slotShown")
    BoxWithConstraints(modifier.fillMaxSize().padding(horizontal = PillPadding), contentAlignment = Alignment.CenterStart) {
        val slot = maxWidth / SLOTS
        /** The end padding of a mark whose right edge is [x] from the middle of its slot, where the icon is. */
        fun endAt(x: Dp) = (slot / 2 - x).coerceAtLeast(0.dp)
        val x by animateDpAsState(slot * maxOf(index, 0), motion, label = "slot")
        Box(
            Modifier
                .offset { IntOffset(x.roundToPx(), 0) }
                .size(slot, SlotHeight)
                .graphicsLayer { alpha = shown }
                .clip(CircleShape)
                .background(c.sel),
        )
        Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            tabs.forEachIndexed { i, tab ->
                val a11yLabel = when {
                    tab.badgeCount > 0 && tab.badgeDot -> "${tab.label}, ${tab.badgeCount} open, unread mentions"
                    tab.badgeCount > 0 -> "${tab.label}, ${tab.badgeCount} open"
                    tab.badgeDot -> "${tab.label}, unread mentions"
                    else -> tab.label
                }
                Slot(slot, a11yLabel, i == index, enabled, { onSelect(tab) }) {
                    ZkIcon(tab.icon, tint = if (i == index) c.t1 else c.t2, size = 22.dp)
                    when {
                        tab.badgeCount > 0 -> {
                            val badgeBg = if (i == index) c.sel else c.surface
                            val text = if (tab.badgeCount > 99) "99+" else tab.badgeCount.toString()
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 4.dp, end = endAt(22.dp))
                                    .widthIn(min = with(LocalDensity.current) { maxOf(18.dp, 12.sp.toDp()) })
                                    .heightIn(min = 18.dp)
                                    .clip(CircleShape)
                                    .background(c.ink)
                                    .border(1.5.dp, badgeBg, CircleShape)
                                    .padding(horizontal = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                ZkText(
                                    text = text,
                                    style = Zk.type.caption.copy(fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold),
                                    color = c.onInk,
                                )
                            }
                        }
                        tab.badgeDot -> {
                            val badgeBg = if (i == index) c.sel else c.surface
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 8.dp, end = endAt(16.dp))
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(c.ink)
                                    .border(1.5.dp, badgeBg, CircleShape),
                            )
                        }
                    }
                }
            }
            Slot(slot, menuLabel, index == TABS, enabled, onMenu) {
                if (menuIcon != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ZkIcon(menuIcon, tint = c.t1, size = 20.dp)
                        ZkIcon(ZkIcons.ChevronsUpDown, Modifier.padding(start = 2.dp), tint = c.t3, size = 13.dp)
                    }
                } else {
                    ZkIcon(ZkIcons.ChevronsUpDown, tint = c.t2, size = 22.dp)
                }
                if (menuLabel != MENU) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 6.dp, end = endAt(if (menuIcon != null) 23.dp else 17.dp))
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(c.ink)
                            .border(2.dp, if (index == TABS) c.sel else c.surface, CircleShape),
                    )
                }
            }
        }
    }
}

private const val MENU = "Menu"

/** What a screen reader calls the menu button: all that its one dot stands for. Without a dot it is [MENU] alone. */
internal fun menuSlotLabel(newElsewhere: Boolean, getStarted: Boolean, update: String? = null): String = buildString {
    append(MENU)
    if (update != null) append(", update to $update")
    if (newElsewhere) append(", new in another workspace")
    if (getStarted) append(", steps to get started")
}

@Composable
private fun Slot(width: Dp, label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit, icon: @Composable BoxScope.() -> Unit) {
    Box(
        Modifier
            .size(width, SlotHeight)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Tab, onClickLabel = label, onClick = onClick)
            .semantics {
                contentDescription = label
                this.selected = selected
            },
        contentAlignment = Alignment.Center,
        content = icon,
    )
}

/** The round search button that sits beside the pill. */
@Composable
fun ZkSearchButton(onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false) {
    val c = Zk.colors
    Box(
        modifier
            .size(ZkDimens.pill)
            .zkFloating(CircleShape)
            .clickable(role = Role.Button, onClickLabel = "Search", onClick = onClick)
            .semantics {
                contentDescription = "Search"
                if (selected) stateDescription = "Showing"
            },
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(Modifier.size(SlotHeight).clip(CircleShape).background(c.sel))
        ZkIcon(ZkIcons.Search, tint = c.t1, size = 22.dp)
    }
}

/**
 * The top of the pill's menu: who is signed in, over a hairline. As in Linear, the avatar,
 * the hairline and the rows' icons line up at [MENU_INSET] from the card's edge.
 */
@Composable
fun ZkMenuHeader(title: String, modifier: Modifier = Modifier, subtitle: String? = null, leading: (@Composable () -> Unit)? = null) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = MENU_INSET), verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                ZkText(title, style = Zk.type.bodyStrong)
                if (subtitle != null) ZkText(subtitle, style = Zk.type.caption, color = Zk.colors.t3)
            }
        }
        ZkDivider(Modifier.padding(horizontal = MENU_INSET).padding(top = 7.dp, bottom = 12.dp))
    }
}

/** Names the group of menu rows under it. */
@Composable
fun ZkMenuLabel(text: String) = ZkText(
    text,
    Modifier.padding(horizontal = MENU_INSET).padding(bottom = 4.dp).semantics { heading() },
    style = Zk.type.caption.copy(fontWeight = FontWeight.SemiBold),
    color = Zk.colors.t3,
)

/** A line between groups of menu rows. */
@Composable
fun ZkMenuDivider() = ZkDivider(Modifier.padding(horizontal = MENU_INSET, vertical = 8.dp))

/**
 * A row of a menu: icon and label, a grey stadium when [selected], for the place you are on. The [suffix] ends the
 * label and stays whole when the label is too long for the row. The [dot] is the one the menu button has for it.
 */
@Composable
fun ZkMenuRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    suffix: String? = null,
    dot: Boolean = false,
) = MenuRow(
    label, onClick, modifier,
    highlighted = selected,
    selected = selected,
    suffix = suffix,
    leading = { ZkIcon(icon, tint = if (selected) Zk.colors.t1 else Zk.colors.t2) },
    trailing = { if (dot) Box(Modifier.size(8.dp).clip(CircleShape).background(Zk.colors.ink)) },
)

/** A way on, taller than the other rows: under its [label] the [next] step, and at the end how far it is. */
@Composable
fun ZkMenuProgressRow(icon: ImageVector, label: String, next: String, count: String, onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .padding(horizontal = PROGRESS_INSET)
        .clip(RoundedCornerShape(18.dp))
        .clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = MENU_INSET - PROGRESS_INSET, vertical = 9.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    ZkIcon(icon, tint = Zk.colors.t2)
    Column(Modifier.weight(1f)) {
        ZkText(label, style = Zk.type.bodyStrong)
        ZkText(next, style = Zk.type.secondary, color = Zk.colors.t3, maxLines = 2)
    }
    ZkText(count, style = Zk.type.secondary, color = Zk.colors.t3)
}

/** A step of a short list: a [done] one is ticked and grey, and takes no tap. */
@Composable
fun ZkMenuStepRow(icon: ImageVector, label: String, done: Boolean, onClick: () -> Unit) = MenuRow(
    label,
    onClick,
    modifier = if (done) Modifier.semantics { stateDescription = "Done" } else Modifier,
    enabled = !done,
    color = if (done) Zk.colors.t3 else Zk.colors.t1,
    leading = { ZkIcon(if (done) ZkIcons.Check else icon, tint = if (done) Zk.colors.t3 else Zk.colors.t2) },
)

/**
 * A row for one of several things to pick, with its picture in [leading]: a check when it is the current one,
 * or how much is new in it. Without [onClick] it only names the thing.
 */
@Composable
fun ZkMenuRow(label: String, leading: @Composable () -> Unit, onClick: (() -> Unit)?, checked: Boolean = false, news: Int = 0) =
    MenuRow(label, onClick, selected = checked, leading = leading) {
        val caption = Zk.type.caption
        when {
            checked -> ZkIcon(ZkIcons.Check, tint = Zk.colors.t1, size = 18.dp)
            news > 0 -> Box(
                Modifier
                    .heightIn(min = 20.dp)
                    .widthIn(min = with(LocalDensity.current) { maxOf(20.dp, caption.lineHeight.toDp()) })
                    .clip(CircleShape)
                    .background(Zk.colors.sel)
                    .padding(horizontal = 6.dp)
                    .clearAndSetSemantics { contentDescription = "$news new" },
                contentAlignment = Alignment.Center,
            ) { ZkText("$news", style = caption.copy(fontWeight = FontWeight.SemiBold)) }
        }
    }

@Composable
private fun MenuRow(
    label: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    selected: Boolean = false,
    suffix: String? = null,
    enabled: Boolean = true,
    color: Color = Zk.colors.t1,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .height(ZkDimens.menuRow)
            .padding(horizontal = MENU_ROW_INSET)
            .clip(CircleShape)
            .then(if (highlighted) Modifier.background(Zk.colors.sel) else Modifier)
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .semantics { this.selected = selected }
            .padding(horizontal = MENU_INSET - MENU_ROW_INSET),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Row(Modifier.weight(1f)) {
            ZkText(label, Modifier.weight(1f, fill = false), color = color)
            if (suffix != null) ZkText(" $suffix")
        }
        trailing()
    }
}

/** Where the menu's content starts, from the card's edge. */
private val MENU_INSET = 24.dp

/** Where a menu row's highlight starts, from the card's edge. */
private val MENU_ROW_INSET = 12.dp
private val PROGRESS_INSET = 8.dp
