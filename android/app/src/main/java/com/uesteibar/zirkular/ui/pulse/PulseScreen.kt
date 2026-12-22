package com.uesteibar.zirkular.ui.pulse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.PulseAnswer
import com.uesteibar.zirkular.api.PulseFact
import com.uesteibar.zirkular.api.PulseFactKind
import com.uesteibar.zirkular.api.PulseMember
import com.uesteibar.zirkular.api.PulseSlot
import com.uesteibar.zirkular.pulse.PulseState
import com.uesteibar.zirkular.pulse.PulseStore
import com.uesteibar.zirkular.pulse.PulseTrouble
import com.uesteibar.zirkular.pulse.SpokenMark
import com.uesteibar.zirkular.pulse.capitalized
import com.uesteibar.zirkular.pulse.known
import com.uesteibar.zirkular.pulse.offlineLabel
import com.uesteibar.zirkular.pulse.quietLine
import com.uesteibar.zirkular.pulse.spoken
import com.uesteibar.zirkular.pulse.whenLabel
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkLargeTitleScaffold
import com.uesteibar.zirkular.ui.components.ZkOfflineState
import com.uesteibar.zirkular.ui.components.ZkReplicaOfflineState
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.lists.rememberNowMs
import com.uesteibar.zirkular.ui.shell.Place
import com.uesteibar.zirkular.ui.shell.pillContentPadding
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The words of the headline between the ones that do something. Large enough to be read this light, on both themes. */
private val HeadlineGrey = Color(0xFF85858F)

/** An answer that is this quick needs no spinner. */
private const val QUICK_ANSWER_MS = 400L

private val Face = 28.dp
private val FaceGap = 12.dp
private val FactIcon = 15.dp
private val FactIconColumn = 26.dp
/** As long as "120 decisions". Longer words are a title, which wraps. */
private const val COUNT_LENGTH = 13
private const val WIDE_SPACE = "\u00a0\u00a0"
private const val TABULAR = "tnum"

private const val HEADLINE_KEY = "headline"
private const val EMPTY_KEY = "empty"
private const val QUIET_KEY = "quiet"
private const val STATE_KEY = "state"

/**
 * The Pulse tab (`Place.Pulse`): what happened in this workspace, said in sentences. The server writes them.
 * The headline's period, members and projects are words that open a list; other words open their issues.
 */
@Composable
fun PulseScreen(session: StoredSession, pulse: PulseStore, replica: ReplicaStore, onRetryReplica: () -> Unit, onOpenIssue: (String) -> Unit) {
    val state by pulse.state.collectAsStateWithLifecycle()
    val replicaState by replica.state.collectAsStateWithLifecycle()
    // Before the phone's data is in, every pick would look like one that is gone.
    LifecycleStartEffect(session, replicaState.ready) {
        if (replicaState.ready) pulse.open(session)
        onStopOrDispose { pulse.leave() }
    }
    val now = rememberNowMs()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var openSlot by rememberSaveable { mutableStateOf<String?>(null) }
    var openings by remember { mutableIntStateOf(0) }
    var issues by rememberSaveable(stateSaver = IssueList.Saver) { mutableStateOf(IssueList("", emptyList())) }
    var issuesOpen by rememberSaveable { mutableStateOf(false) }

    val answer = state.answer?.takeIf { replicaState.ready && state.trouble != PulseTrouble.NeedsNewerServer }
    val offline = answer?.takeIf { state.trouble == PulseTrouble.Offline }?.let { offlineLabel(it.until, now) }
    val openIssues = { mark: SpokenMark, words: String ->
        if (mark.issues.size == 1) {
            onOpenIssue(mark.issues.single())
        } else {
            issues = IssueList(capitalized(words), mark.issues)
            issuesOpen = true
        }
    }
    val pickedMembers = known(state.picks.members, replicaState.view.members.keys)

    ZkLargeTitleScaffold(
        compactTitle = { PulseTitle(Zk.type.heading, offline) },
        largeTitle = { PulseTitle(Zk.type.title, offline, Modifier.semantics { heading() }) },
        listState = list,
        contentPadding = pillContentPadding(),
    ) {
        when {
            answer != null -> {
                item(key = HEADLINE_KEY) {
                    Headline(answer, replicaState.view, openSlot, openIssues) { slot ->
                        openings++
                        openSlot = slot
                    }
                }
                items(answer.members, key = { it.id }) { member ->
                    MemberSection(member, replicaState.view, now, alone = pickedMembers == listOf(member.id), openIssues) {
                        pulse.showOnly(member.id)
                        scope.launch { list.animateScrollToItem(0) }
                    }
                }
                if (answer.members.isEmpty()) {
                    item(key = EMPTY_KEY) {
                        ZkText(
                            "Nobody changed anything here in this period.",
                            Modifier.padding(horizontal = ZkDimens.page).padding(top = 32.dp),
                            style = Zk.type.body,
                            color = Zk.colors.t3,
                            maxLines = Int.MAX_VALUE,
                        )
                    }
                }
                if (answer.quiet.isNotEmpty()) {
                    item(key = QUIET_KEY) {
                        Column(Modifier.padding(horizontal = ZkDimens.page).padding(top = 32.dp)) {
                            ZkDivider()
                            Spacer(Modifier.height(18.dp))
                            ZkText(quietLine(answer.quiet, now), style = Zk.type.secondary, color = Zk.colors.t3, maxLines = Int.MAX_VALUE)
                        }
                    }
                }
            }
            !replicaState.ready && replicaState.connection == ConnectionState.Offline ->
                centred { ZkReplicaOfflineState(replicaState, onRetryReplica) }
            replicaState.ready && state.trouble != null -> centred { Trouble(state.trouble, pulse::retry) }
            else -> centred { SlowSpinner() }
        }
    }

    if (answer != null) Pickers(openSlot, openings, state, answer, pickedMembers, replicaState.view, session.member.id, pulse) { openSlot = null }
    IssueListSheet(
        visible = issuesOpen,
        list = issues,
        replica = replicaState.view,
        onOpen = {
            issuesOpen = false
            onOpenIssue(it)
        },
        onDismiss = { issuesOpen = false },
    )
}

private fun LazyListScope.centred(content: @Composable LazyItemScope.() -> Unit) = item(key = STATE_KEY) {
    Box(Modifier.fillParentMaxHeight(0.7f).fillMaxWidth(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun PulseTitle(style: TextStyle, offline: String?, modifier: Modifier = Modifier) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ZkText(Place.Pulse.label, modifier.alignByBaseline(), style = style)
        if (offline != null) {
            ZkText(
                offline,
                Modifier.alignByBaseline().semantics { liveRegion = LiveRegionMode.Polite },
                style = Zk.type.secondary,
                color = Zk.colors.t3,
            )
        }
    }
}

/** Why there is no page, not even one from before. */
@Composable
private fun Trouble(trouble: PulseTrouble?, onRetry: () -> Unit) = when (trouble) {
    PulseTrouble.NeedsNewerServer -> ZkEmptyState(ZkIcons.Activity, "Pulse needs a newer server.")
    PulseTrouble.Offline -> ZkOfflineState(message = "The Pulse shows here once you are back.", onRetry = onRetry)
    else -> ZkEmptyState(
        ZkIcons.Activity,
        "Cannot load the Pulse",
        message = "The server did not answer as expected.",
        actionLabel = "Try again",
        onAction = onRetry,
    )
}

@Composable
private fun SlowSpinner() {
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(QUICK_ANSWER_MS)
        slow = true
    }
    if (slow) ZkSpinner()
}

@Composable
private fun Pickers(
    openSlot: String?,
    openings: Int,
    state: PulseState,
    answer: PulseAnswer,
    pickedMembers: List<String>,
    replica: Replica,
    meId: String,
    pulse: PulseStore,
    onDismiss: () -> Unit,
) {
    PeriodPicker(openSlot == PulseSlot.PERIOD, state.picks.period, answer, replica, pulse::pickPeriod, onDismiss)
    val picked = mapOf(
        PulseSlot.MEMBERS to pickedMembers,
        PulseSlot.PROJECTS to known(state.picks.projects, replica.projects.keys),
    )
    for ((slot, ids) in picked) {
        FilterPicker(
            visible = openSlot == slot,
            opening = openings,
            slot = slot,
            picked = ids,
            answer = answer,
            replica = replica,
            meId = meId,
            onToggle = { pulse.toggle(slot, it) },
            onAll = { pulse.clear(slot) },
            onDismiss = onDismiss,
        )
    }
}

private val TextStyle.em: Dp
    @Composable get() = with(LocalDensity.current) { fontSize.toDp() }

/** The height of a line. With a large font Android keeps its ratio to the letters, not its own size in sp. */
private val TextStyle.line: Dp
    @Composable get() = em * (lineHeight.value / fontSize.value)

@Composable
private fun Headline(
    answer: PulseAnswer,
    replica: Replica,
    openSlot: String?,
    onOpenIssues: (SpokenMark, String) -> Unit,
    onOpenSlot: (String) -> Unit,
) {
    val style = Zk.type.title.copy(
        color = HeadlineGrey,
        fontSize = 25.sp,
        lineHeight = 39.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (-0.024).em,
        lineBreak = LineBreak.Paragraph,
    )
    val em = style.em
    val strong = SpanStyle(color = Zk.colors.t1)
    Sentence(style, Modifier.fillMaxWidth().padding(horizontal = ZkDimens.page).padding(top = 6.dp)) {
        say(spoken(answer.headline.pieces)) { mark, words ->
            val slot = mark.slot
            if (slot == null) {
                issues(mark, words, strong, onOpenIssues)
            } else {
                val tiles = tilesOf(slot, answer)
                tap("${slotLabel(slot)}: $words", "Choose", { onOpenSlot(slot) }) {
                    if (tiles.isNotEmpty()) {
                        picture("$slot:tiles", tilesWidthEm(tiles.size)) { Tiles(slot, tiles, answer, replica, em) }
                        joined()
                    }
                    words(words, strong)
                    joined()
                    picture("$slot:chevron", CHEVRON_WIDTH_EM) { SelectorChevron(openSlot == slot, HeadlineGrey, em) }
                }
                joined()
            }
        }
    }
}

/** Words that open what they are about: one issue by its page, several as a list. A count stays with what it counts. */
private fun SentenceText.issues(mark: SpokenMark, words: String, strong: SpanStyle, onOpen: (SpokenMark, String) -> Unit) =
    tap(words, if (mark.issues.size == 1) "Open the issue" else "Show the issues", { onOpen(mark, words) }) {
        words(if (words.length <= COUNT_LENGTH) words.replace(' ', '\u00a0') else words, strong)
    }

/** What one member did: their face, one sentence with the time of their last activity, and the facts under it. */
@Composable
private fun MemberSection(
    member: PulseMember,
    replica: Replica,
    now: Long,
    alone: Boolean,
    onOpenIssues: (SpokenMark, String) -> Unit,
    onName: () -> Unit,
) {
    val c = Zk.colors
    val style = Zk.type.body.copy(color = c.t3, fontSize = 17.sp, lineHeight = 28.sp)
    val strong = SpanStyle(color = c.t1, fontWeight = FontWeight.Medium)
    val time = SpanStyle(fontSize = Zk.type.secondary.fontSize, fontFeatureSettings = TABULAR)
    val name = if (member.you) YOU else member.name
    Row(Modifier.fillMaxWidth().padding(horizontal = ZkDimens.page).padding(top = 26.dp)) {
        Box(Modifier.height(style.line).clearAndSetSemantics {}, contentAlignment = Alignment.Center) { MemberFace(member.id, replica, Face) }
        Spacer(Modifier.width(FaceGap))
        Column(Modifier.weight(1f)) {
            Sentence(style) {
                tap(name, if (alone) "Show everyone" else "Show only $name", onName) {
                    words(name, strong.copy(fontWeight = FontWeight.SemiBold))
                }
                words(" ")
                say(spoken(member.result.pieces)) { mark, words -> issues(mark, words, strong, onOpenIssues) }
                member.lastAt?.let { at ->
                    // Tied to the word before it: alone on a line it would say nothing.
                    words(WIDE_SPACE)
                    words(whenLabel(at, now).replace(' ', '\u00a0'), time)
                }
            }
            member.facts.forEach { Fact(it, onOpenIssues) }
        }
    }
}

private fun factIcon(kind: String): ImageVector = when (kind) {
    PulseFactKind.REVIEW -> ZkIcons.Undo2
    PulseFactKind.SLOW -> ZkIcons.Gauge
    PulseFactKind.NOW -> ZkIcons.CircleDot
    PulseFactKind.BLOCKED -> ZkIcons.Ban
    PulseFactKind.WAITING -> ZkIcons.Pause
    PulseFactKind.NEEDS_YOU -> ZkIcons.Split
    else -> ZkIcons.Activity
}

@Composable
private fun Fact(fact: PulseFact, onOpenIssues: (SpokenMark, String) -> Unit) {
    val c = Zk.colors
    val needsYou = fact.kind == PulseFactKind.NEEDS_YOU
    val style = Zk.type.body.copy(color = if (needsYou) c.t1 else c.t3, fontSize = 15.sp, lineHeight = 22.sp)
    Row(Modifier.fillMaxWidth().padding(top = 7.dp)) {
        Box(Modifier.width(FactIconColumn).height(style.line), contentAlignment = Alignment.CenterStart) {
            ZkIcon(factIcon(fact.kind), tint = if (needsYou) c.t1 else c.t3, size = FactIcon)
        }
        Sentence(style, Modifier.weight(1f)) {
            say(spoken(fact.pieces, ownLine = true)) { mark, words ->
                issues(mark, words, SpanStyle(color = c.t1, fontWeight = FontWeight.Medium), onOpenIssues)
            }
        }
    }
}
