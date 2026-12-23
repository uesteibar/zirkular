package com.uesteibar.zirkular.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The periods the Pulse can ask for. [LEFT] is since the reader was last here, offered only when that is known. */
object PulsePeriod {
    const val LEFT = "left"
    const val DAY = "24h"
    const val WEEK = "7d"

    /** A moment the reader picked. The server answers with it, and offers no such period. */
    const val SINCE = "since"
}

/** The words of the headline that are a selector. */
object PulseSlot {
    const val PERIOD = "period"
    const val MEMBERS = "members"
    const val PROJECTS = "projects"
}

/** What a fact is about: it picks the icon. */
object PulseFactKind {
    const val ACTIVITY = "activity"
    const val REVIEW = "review"
    const val SLOW = "slow"
    const val NOW = "now"
    const val BLOCKED = "blocked"
    const val WAITING = "waiting"
    const val NEEDS_YOU = "needs_you"
}

/** Words of a sentence. With [issues] they open those issues, and with [slot] they are a selector. */
@Serializable
data class PulsePiece(
    val text: String,
    val issues: List<String> = emptyList(),
    val slot: String? = null,
    /** On a filter's selector, who its words stand for. */
    val ids: List<String> = emptyList(),
)

/** A sentence, whole and in pieces. */
@Serializable
data class PulseLine(val text: String = "", val pieces: List<PulsePiece> = emptyList())

@Serializable
data class PulsePeriodSaid(val id: String, val text: String)

@Serializable
data class PulsePeriodChoice(val id: String, val since: Long, val text: String)

@Serializable
data class PulseSelected(val projects: List<String> = emptyList(), val members: List<String> = emptyList())

@Serializable
data class PulseChoice(val id: String, val name: String, val finished: Int = 0)

@Serializable
data class PulseChoices(
    val projects: List<PulseChoice> = emptyList(),
    val members: List<PulseChoice> = emptyList(),
    @SerialName("all_projects") val allProjects: Int = 0,
    val everyone: Int = 0,
    /** The words for every member. A cached answer, or an older server, has none. */
    @SerialName("everyone_label") val everyoneLabel: String = "Everyone",
)

@Serializable
data class PulseFact(val kind: String, val text: String = "", val pieces: List<PulsePiece> = emptyList())

@Serializable
data class PulseMember(
    val id: String,
    val name: String,
    val you: Boolean = false,
    /** Null when they did nothing themselves in the log. */
    @SerialName("last_at") val lastAt: Long? = null,
    val result: PulseLine = PulseLine(),
    val facts: List<PulseFact> = emptyList(),
)

/** What `GET /api/pulse` answers, as far as the page reads it. The server writes every sentence. */
@Serializable
data class PulseAnswer(
    val since: Long,
    val until: Long,
    val period: PulsePeriodSaid,
    val periods: List<PulsePeriodChoice> = emptyList(),
    val selected: PulseSelected = PulseSelected(),
    val choices: PulseChoices = PulseChoices(),
    val headline: PulseLine,
    val members: List<PulseMember> = emptyList(),
)

/** What to ask of `GET /api/pulse`. No project, or no member, means all of them. */
data class PulseQuery(
    val since: String,
    val tz: String,
    val projects: List<String> = emptyList(),
    val members: List<String> = emptyList(),
)
