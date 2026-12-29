package com.uesteibar.zirkular.ui.setup

import com.uesteibar.zirkular.ui.shell.PROJECT_PAGE
import com.uesteibar.zirkular.ui.shell.Place

/** What the person looks at. */
data class Screen(
    val route: String?,
    /** The question that is open. */
    val request: String? = null,
    /** A sheet or a menu is over the page. */
    val isCovered: Boolean = false,
) {
    /** A tab or the project: nothing that is being read. */
    val isList: Boolean get() = route == PROJECT_PAGE || Place.of(route)?.slot == Place.Slot.Tab
}

private enum class Turn { Now, Later, Never }

/** Whether the project may take the place of [screen]: an Inbox with nothing open, now or once what covers it goes. */
private fun turnFor(screen: Screen, answered: String?, asks: Boolean): Turn = when {
    screen.route == Place.Inbox.route -> if (asks || screen.isCovered) Turn.Later else Turn.Now
    screen.request != null && screen.request == answered -> Turn.Later
    else -> Turn.Never
}

/** Whether "You are set up" may show over [screen]. */
private fun isFree(screen: Screen, asks: Boolean): Boolean =
    screen.isList && !screen.isCovered && !(asks && screen.route == Place.Inbox.route)

/** What opens by itself. */
enum class Move { None, Project, End }

/** When the project opens by itself (`step`), and the end of the steps. They never take away what the person reads. */
class SetUpMoves {
    private var last: String? = null
    private var lastAt: At? = null
    private var hasHeard = false
    private var projectWaits = false
    private var endWaits = false

    /** Whether the last [look] saw the steps turn to the end while the app was in use. */
    var turnedToEnd = false
        private set

    /** Looks at the steps again. [asks]: a question to the person is open. */
    fun look(now: Steps.On, caughtUp: Boolean, asks: Boolean, screen: Screen): Move {
        // What was on the board before this visit still comes in: that is no news.
        val before = last.takeIf { hasHeard }
        val beforeAt = lastAt.takeIf { hasHeard }
        hasHeard = hasHeard || caughtUp
        val move = step(now.s, Seen(before, folded = screen.route != Place.GetStarted.route))
        last = move.seen
        lastAt = now.where
        turnedToEnd = beforeAt != null && beforeAt != At.End && now.where == At.End
        val turn = if (move.board || projectWaits) turnFor(screen, now.s.last?.id, asks) else Turn.Never
        projectWaits = turn == Turn.Later
        endWaits = screen.route != Place.GetStarted.route && now.where == At.End && (endWaits || (before != null && before != move.seen))
        return when {
            turn == Turn.Now -> Move.Project
            endWaits && isFree(screen, asks) -> Move.End.also { endWaits = false }
            else -> Move.None
        }
    }
}
