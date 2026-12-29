package com.uesteibar.zirkular.ui.setup

import com.uesteibar.zirkular.ui.shell.Place

/** What the person looks at. */
data class Screen(
    val route: String?,
    /** The question that is open. */
    val request: String? = null,
    /** A sheet or a menu is over the page. */
    val isCovered: Boolean = false,
)

private enum class Turn { Now, Later, Never }

/** Whether the project may take the place of [screen]: an Inbox with nothing open, now or once what covers it goes. */
private fun turnFor(screen: Screen, answered: String?, asks: Boolean): Turn = when {
    screen.route == Place.Inbox.route -> if (asks || screen.isCovered) Turn.Later else Turn.Now
    screen.request != null && screen.request == answered -> Turn.Later
    else -> Turn.Never
}

/** When the project opens by itself (`step`). It never takes away what the person reads. */
class SetUpMoves {
    private var last: String? = null
    private var hasHeard = false
    private var waits = false

    /** Looks at the steps again. [asks]: a question to the person is open. True when the project opens now. */
    fun look(now: Steps.On, caughtUp: Boolean, asks: Boolean, screen: Screen): Boolean {
        // What was on the board before this visit still comes in: that is no news.
        val before = last.takeIf { hasHeard }
        hasHeard = hasHeard || caughtUp
        val move = step(now.s, Seen(before, folded = screen.route != Place.GetStarted.route))
        last = move.seen
        val turn = if (move.board || waits) turnFor(screen, now.s.last?.id, asks) else Turn.Never
        waits = turn == Turn.Later
        return turn == Turn.Now
    }
}
