package com.uesteibar.zirkular.ui.members

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Claim
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.LIST_ORDER
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.openCount
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.net.URI
import java.net.URLDecoder
import kotlin.math.roundToLong

private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60L * MINUTE_MS
private const val DAY_MS = 24L * HOUR_MS
private const val WEEK_MS = 7L * DAY_MS

/** Compact age matching `web/src/ui/time.ts`: now, 5m, 3h, 2d, 1w. */
fun rel(at: Long, now: Long): String {
    val ms = (now - at).coerceAtLeast(0L)
    if (ms < MINUTE_MS) return "now"
    if (ms < HOUR_MS) return "${(ms.toDouble() / MINUTE_MS).roundToLong()}m"
    if (ms < DAY_MS) return "${ms / HOUR_MS}h"
    if (ms < WEEK_MS) return "${ms / DAY_MS}d"
    return "${ms / WEEK_MS}w"
}

/** Compact age with "ago", matching `web/src/ui/time.ts` `relLong`. */
fun relShort(at: Long, now: Long): String {
    val r = rel(at, now)
    return if (r == "now") "just now" else "$r ago"
}

/** Spelled-out age for claims and devices ("just now", "12 minutes ago", "2 hours ago", "3 days ago"). */
fun relSpelled(at: Long, now: Long): String {
    val ms = (now - at).coerceAtLeast(0L)
    if (ms < MINUTE_MS) return "just now"
    val (n, unit) = when {
        ms < HOUR_MS -> (ms / MINUTE_MS) to "minute"
        ms < DAY_MS -> (ms / HOUR_MS) to "hour"
        else -> (ms / DAY_MS) to "day"
    }
    return "$n $unit${if (n == 1L) "" else "s"} ago"
}

/** How long until something lapses: `in 7 days`, `in 3 hours`, `in 10 minutes` (`web/src/ui/time.ts`). */
fun expiresIn(at: Long, now: Long): String {
    val ms = at - now
    if (ms <= 0L) return "now"
    if (ms < MINUTE_MS) return "in under a minute"
    if (ms < HOUR_MS) return "in ${plural(ms / MINUTE_MS, "minute")}"
    if (ms < DAY_MS) return "in ${plural(ms / HOUR_MS, "hour")}"
    return "in ${plural((ms.toDouble() / DAY_MS).roundToLong(), "day")}"
}

private fun plural(n: Long, unit: String): String = "$n $unit${if (n == 1L) "" else "s"}"

/** Whether a claim has passed its expiry time. */
fun isClaimStale(claim: Claim, now: Long): Boolean = claim.expiresAt <= now

/** Issues currently claimed by [memberId], active first then by key. */
fun claimsByMember(r: Replica, memberId: String, now: Long): List<Issue> =
    r.issues.values
        .filter { it.claim?.member == memberId }
        .sortedWith(
            compareBy<Issue>(
                { it.claim?.let { c -> isClaimStale(c, now) } ?: true },
                { it.number },
                { it.key },
            ),
        )

/** Pending requests waiting on a human (for an agent) or waiting on [memberId] (for a human). */
fun waitingRequestsForMember(r: Replica, member: Member): List<AgentRequest> =
    r.requests.values
        .filter { req ->
            req.state == AgentRequest.PENDING &&
                (if (member.isAgent) req.from else req.to) == member.id
        }
        .sortedBy { it.createdAt }

/** Issues assigned to [memberId] (excluding canceled), active statuses first. */
fun assignedIssuesOf(r: Replica, memberId: String): List<Issue> =
    r.issues.values
        .filter { it.assigneeId == memberId && it.status != IssueStatus.Canceled.wire }
        .sortedWith(
            compareBy<Issue>(
                { LIST_ORDER.indexOf(it.status).let { idx -> if (idx < 0) LIST_ORDER.size else idx } },
                { -it.updatedAt },
                { it.key },
            ),
        )

/** One-line subtitle for a row in the Members list, matching the approved design demo. */
fun memberRowSubtitle(r: Replica, member: Member, meId: String, now: Long): String {
    val open = openCount(r, member.id)
    return if (member.isAgent) {
        val activeClaim = claimsByMember(r, member.id, now).firstOrNull { c ->
            c.claim != null && !isClaimStale(c.claim, now)
        }
        buildString {
            append("Agent · ")
            append(open)
            append(" open")
            if (activeClaim != null) {
                append(" · on ")
                append(activeClaim.key)
            }
        }
    } else {
        val role = memberRoleLabel(member)
        buildString {
            append(role)
            if (member.id == meId) append(" · you")
            append(" · ")
            append(open)
            append(" open")
        }
    }
}

fun memberRoleLabel(member: Member): String =
    member.role?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() } ?: "Member"

fun platformLabel(platform: String): String = when (platform.lowercase()) {
    "android" -> "Android"
    "ios" -> "iOS"
    else -> platform.replaceFirstChar { it.uppercase() }
}

/** Resolves a server-returned invite URL against [server] when it is relative. */
fun resolveInviteUrl(server: String, url: String): String =
    if (url.startsWith("/")) "${server.trimEnd('/')}$url" else url

/** Extracts the `server` query parameter from a `zirkular://pair?server=...&code=...` URL. */
fun serverOfPairingUrl(url: String, fallback: String): String {
    val query = runCatching { URI(url).rawQuery }.getOrNull() ?: return fallback
    for (part in query.split('&')) {
        val idx = part.indexOf('=')
        if (idx <= 0) continue
        if (part.substring(0, idx) == "server") {
            return runCatching { URLDecoder.decode(part.substring(idx + 1), "UTF-8") }.getOrDefault(fallback)
        }
    }
    return fallback
}

/** Summary of a request's kind (matches `web/src/views/decision/kind.ts`). */
data class RequestKindInfo(val label: String, val iconName: String)

private val ANSWER_TYPES = setOf("draft", "approval", "variants", "choice", "multi", "number", "range", "text")

fun requestKind(request: AgentRequest): RequestKindInfo {
    val blocks = request.blocks.mapNotNull { it as? JsonObject }
    val firstAnswer = blocks.firstOrNull { block ->
        (block["type"] as? JsonPrimitive)?.content in ANSWER_TYPES
    }
    val type = (firstAnswer?.get("type") as? JsonPrimitive)?.content
    return when (type) {
        "draft" -> {
            val format = (firstAnswer["format"] as? JsonPrimitive)?.content
            if (format == "email") RequestKindInfo("Approve email", "mail")
            else RequestKindInfo("Approve draft", "file-text")
        }
        "approval" -> RequestKindInfo("Approve", "thumbs-up")
        "variants" -> {
            val hasDemo = runCatching {
                firstAnswer["options"]?.jsonArray?.any { opt ->
                    opt.jsonObject["demo"] != null
                } ?: false
            }.getOrDefault(false)
            if (hasDemo) RequestKindInfo("Try and pick", "app-window")
            else RequestKindInfo("Pick a design", "layout-grid")
        }
        "choice" -> {
            val hasCompare = blocks.any { (it["type"] as? JsonPrimitive)?.content == "compare" }
            if (hasCompare) RequestKindInfo("Compare", "columns-2")
            else RequestKindInfo("Choose", "list")
        }
        "multi" -> RequestKindInfo("Pick several", "list-checks")
        "number", "range" -> RequestKindInfo("Set a value", "sliders-horizontal")
        else -> RequestKindInfo("Question", "message-square")
    }
}
