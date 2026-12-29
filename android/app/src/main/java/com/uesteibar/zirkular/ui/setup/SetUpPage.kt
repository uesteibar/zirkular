package com.uesteibar.zirkular.ui.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.icons.ZkGlyphs
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.shell.Place
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating

/** "Get started": the question who sets up the workspace, then the four steps with the open one unfolded, then the end. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetUpPage(first: FirstSteps, tools: SetUpTools, go: SetUpGo) {
    // The last one stays on the page while it goes.
    var shown by remember { mutableStateOf(first.on) }
    LaunchedEffect(first.on) { if (first.on != null) shown = first.on }
    val on = first.on ?: shown
    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        ZkTopBar(title = Place.GetStarted.label, trailing = { Chip(if (on?.where == At.Fork) "Skip" else "Close", go::close) })
        Column(
            Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = ZkDimens.page)
                // The pill is behind the keyboard.
                .padding(top = 14.dp, bottom = if (WindowInsets.isImeVisible) ZkDimens.page else ZkDimens.pillClearance),
        ) {
            when (on?.where) {
                null -> Unit
                At.Fork -> Fork(tools.name) { way -> first.keep { copy(way = way) } }
                At.End -> End(on.s, go::close)
                else -> StepList(on, first, tools, go)
            }
        }
    }
}

@Composable
private fun Chip(label: String, onClick: () -> Unit) = Box(
    Modifier.height(ZkDimens.control).zkFloating(CircleShape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 18.dp),
    contentAlignment = Alignment.Center,
) { ZkText(label, style = Zk.type.label) }

@Composable
private fun Hello(title: String, text: String, strong: String? = null) {
    ZkText(title, Modifier.semantics { heading() }, style = Zk.type.title.copy(lineBreak = LineBreak.Heading), maxLines = Int.MAX_VALUE)
    Words(text, Modifier.padding(top = 8.dp, bottom = 22.dp), strong = strong, color = Zk.colors.t3)
}

/** The question at the start. */
@Composable
private fun Fork(name: String, onPick: (Way) -> Unit) {
    Hello(
        "Welcome${if (name.isBlank()) "" else ", $name"}. Who sets up your workspace?",
        "Either way you send one line to your agent, and nothing starts until you say yes.",
    )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        WayCard("Let your agent do it", "It proposes issues from what you are working on, and you pick.", { onPick(Way.Agent) }) {
            Tile(ZkGlyphs.Orbit, isInk = true)
        }
        WayCard("Set it up yourself", "You name a project, connect your agent and write the first issues.", { onPick(Way.Self) }) {
            Tile(ZkIcons.UserRound, isInk = false)
        }
    }
}

@Composable
private fun Tile(icon: ImageVector, isInk: Boolean) {
    val c = Zk.colors
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(if (isInk) c.ink else c.hover), Alignment.Center) {
        ZkIcon(icon, tint = if (isInk) c.onInk else c.t1, size = if (isInk) 22.dp else 20.dp)
    }
}

@Composable
private fun WayCard(title: String, text: String, onClick: () -> Unit, tile: @Composable () -> Unit) {
    val c = Zk.colors
    val shape = RoundedCornerShape(ZkDimens.cardRadius)
    Row(
        Modifier
            .fillMaxWidth()
            .zkFloating(shape)
            .border(1.dp, c.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 18.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        tile()
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            ZkText(title, style = Zk.type.bodyStrong, maxLines = 2)
            Words(text, style = Zk.type.secondary, color = c.t3)
        }
        ZkIcon(ZkIcons.ChevronRight, tint = c.t4, size = 18.dp)
    }
}

@Composable
private fun End(s: SetUp, onDone: () -> Unit) {
    val c = Zk.colors
    Box(Modifier.padding(top = 6.dp, bottom = 18.dp).size(48.dp).clip(CircleShape).background(c.ink), Alignment.Center) {
        ZkIcon(ZkIcons.Check, tint = c.onInk, size = 22.dp)
    }
    Hello(ALL_DONE, after(s), strong = "Todo")
    ZkButton("Done", onDone, Modifier.fillMaxWidth())
}

@Composable
private fun StepList(on: Steps.On, first: FirstSteps, tools: SetUpTools, go: SetUpGo) {
    on.rows.forEachIndexed { n, row ->
        val isOpen = n == on.where.row
        Row(Modifier.fillMaxWidth().padding(bottom = 22.dp), Arrangement.spacedBy(14.dp)) {
            Number(n + 1, row.state, isOpen)
            Column(Modifier.weight(1f)) {
                StepName(if (isOpen) titleOf(on) else row.text, row.state, isOpen)
                if (isOpen) OpenStep(on, row, first, tools, go) else row.detail?.let { Words(it, Modifier.padding(top = 2.dp), style = Zk.type.secondary, color = Zk.colors.t3) }
            }
        }
    }
    if (canGoBack(on, first.phone.mine)) BackButton { first.keep { copy(way = null) } }
}

@Composable
private fun StepName(name: String, state: RowState, isOpen: Boolean) {
    val said = if (isOpen) Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite } else Modifier.semantics { if (state == RowState.Done) stateDescription = "Done" }
    val style = if (isOpen) Zk.type.headline else Zk.type.body.copy(lineHeight = Zk.type.headline.lineHeight)
    ZkText(name, said, style = style, color = if (isOpen) Zk.colors.t1 else Zk.colors.t3, maxLines = Int.MAX_VALUE)
}

@Composable
private fun Number(n: Int, state: RowState, isOpen: Boolean) {
    val c = Zk.colors
    val disc = Modifier.size(26.dp).clip(CircleShape)
    Box(if (isOpen) disc.background(c.ink) else disc.border(1.5.dp, c.line2, CircleShape), Alignment.Center) {
        if (state == RowState.Done) {
            ZkIcon(ZkIcons.Check, tint = c.t3, size = 14.dp)
        } else {
            ZkText("$n", Modifier.clearAndSetSemantics {}, style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium), color = if (isOpen) c.onInk else c.t3)
        }
    }
}

@Composable
private fun BackButton(onClick: () -> Unit) = Box(
    Modifier.height(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 4.dp),
    contentAlignment = Alignment.Center,
) { ZkText("Back", color = Zk.colors.t3) }
