package com.uesteibar.zirkular.ui.setup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavBackStackEntry
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.ui.components.LocalZkOverlayHost
import com.uesteibar.zirkular.ui.inbox.pendingRequestCount
import com.uesteibar.zirkular.ui.push.PushCardTurn
import com.uesteibar.zirkular.ui.shell.GetStartedMark
import com.uesteibar.zirkular.ui.shell.Person
import com.uesteibar.zirkular.ui.shell.Place
import kotlinx.coroutines.delay

private const val SECOND_MS = 1_000L

/** The first steps of the person in the open workspace, and what changes them. */
class FirstSteps(val steps: Steps, val phone: OnPhone, val replica: ReplicaStore, private val store: KeptSteps, val card: PushCardTurn, private val onFinished: () -> Unit) {
    val on: Steps.On? get() = steps as? Steps.On

    fun keep(change: Kept.() -> Kept) = store.keep(phone.key, change)

    /** What the store has now, which may be newer than [phone]. */
    fun keptNow(): Kept? = store.state.value?.get(setUpKey(phone.key))

    /** The four steps are done and read. */
    fun finish() {
        onFinished()
        store.end(phone.key)
    }
}

@Composable
fun rememberFirstSteps(
    replica: ReplicaStore,
    state: ReplicaState,
    key: ReplicaKey,
    person: Person,
    marks: Map<String, GetStartedMark>?,
    store: KeptSteps,
    card: PushCardTurn,
    onMark: (ReplicaKey, GetStartedMark) -> Unit,
): FirstSteps {
    val kept by store.state.collectAsState()
    var now by remember { mutableLongStateOf(replica.now()) }
    val phone = OnPhone(key, person, kept, marks)
    val steps = remember(state, phone, now) { stepsOf(state, phone, now) }
    val runs = steps is Steps.On && isTimed(steps.s, steps.where)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(runs, lifecycle) {
        if (runs) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = replica.now()
                delay(SECOND_MS)
            }
        }
    }
    return FirstSteps(steps, phone, replica, store, card) { onMark(key, GetStartedMark.Finished) }
}

/** What the steps do by themselves. Once, in the shell. [linked]: a link is about to open its page. */
@Composable
fun SetUpEffects(first: FirstSteps, state: ReplicaState, entry: NavBackStackEntry?, menuOpen: Boolean, linked: Boolean, go: SetUpGo) {
    val sheets = LocalZkOverlayHost.current?.entries?.isNotEmpty() == true
    val screen = Screen(
        route = entry?.destination?.route,
        request = entry?.takeIf { it.destination.route?.startsWith("request/") == true }?.arguments?.getString("id"),
        // A popover takes the focus of the window.
        isCovered = menuOpen || sheets || !LocalWindowInfo.current.isWindowFocused,
    )
    val isFree = screen.isList && !menuOpen && !sheets && !linked
    BeginEffect(first, opensByItself(first.steps, first.phone.mine, first.phone.mark, isFree), go)
    WhoActedEffect(first, state.connection)
    CardEffect(first)
    LeaveEffect(first, screen, go)
    MoveEffect(first, state, screen, go)
}

/** From their first look on, the steps are theirs on this phone: also once the workspace is not empty any more. */
@Composable
private fun BeginEffect(first: FirstSteps, opens: Boolean, go: SetUpGo) {
    val hasOldCode = first.on?.s?.agent != null && first.phone.mine?.code != null
    LaunchedEffect(opens) {
        if (!opens) return@LaunchedEffect
        first.keep { this }
        go.page()
    }
    LaunchedEffect(hasOldCode) { if (hasOldCode) first.keep { withoutCode() } }
}

private val NOT_STARTED = setOf(IssueStatus.Backlog.wire, IssueStatus.Todo.wire)

/** The issue that was started nobody here knows how. */
private fun startedUnknown(s: SetUp): String? = if (s.claimedAs == null) s.theirs.find { it.status !in NOT_STARTED }?.key else null

/**
 * What came with the snapshot does not say who did it. Two issues matter: the one of the last answer, and the first to
 * be started, also for when it went to Todo.
 */
@Composable
private fun WhoActedEffect(first: FirstSteps, connection: ConnectionState) {
    val on = first.on
    val asked = on?.s?.unheard?.issueKey
    val started = on?.let { if (it.where == At.Todo) first(it.s)?.key else startedUnknown(it.s) }
    LaunchedEffect(asked, connection) { asked?.let { first.replica.loadHistory(it) } }
    LaunchedEffect(started, connection) { started?.let { first.replica.loadHistory(it) } }
}

/** Tells the card for notifications who has just paired. */
@Composable
private fun CardEffect(first: FirstSteps) {
    val waits by first.card.waitsForWho.collectAsStateWithLifecycle()
    val isKnown = first.steps != Steps.Unknown
    LaunchedEffect(waits, isKnown) { if (waits && isKnown) first.card.known(inSteps = first.on != null) }
}

/** What leaving the page does, whichever way they leave it. */
@Composable
private fun LeaveEffect(first: FirstSteps, screen: Screen, go: SetUpGo) {
    val isOnPage = screen.route == Place.GetStarted.route
    var wasOnPage by remember { mutableStateOf(false) }
    var hasSeenEnd by remember { mutableStateOf(false) }
    val isEnd = first.on?.where == At.End
    LaunchedEffect(isOnPage, isEnd) {
        if (isOnPage) {
            wasOnPage = true
            hasSeenEnd = isEnd
        } else if (wasOnPage) {
            wasOnPage = false
            // Not over the question or the issue that the page itself opened.
            if (screen.isList) first.card.offer()
            if (hasSeenEnd) first.finish()
        }
    }
    val isGone = isOnPage && first.steps == Steps.Off
    LaunchedEffect(isGone) { if (isGone) go.close() }
}

@Composable
private fun MoveEffect(first: FirstSteps, state: ReplicaState, screen: Screen, go: SetUpGo) {
    val moves = remember { SetUpMoves() }
    val on = first.on ?: return
    val asks = pendingRequestCount(state.view.requests.values.toList(), first.phone.person.me) > 0
    LaunchedEffect(on, state.caughtUp, asks, screen) {
        val move = moves.look(on, state.caughtUp, asks, screen)
        if (moves.turnedToEnd) go.showDoneOnBoard(on.s.project)
        when (move) {
            Move.Project -> go.project(on.s.project)
            Move.End -> go.page()
            Move.None -> Unit
        }
    }
}
