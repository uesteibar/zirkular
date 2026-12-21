package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.model.IssueStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** The fixtures of the web's reducer tests: events with a growing seq, written by `u1` at `1000 + seq`. */
class Events {
    private var seq = 0L

    fun ev(kind: String, payload: String = "{}", issueKey: String? = null, actor: String = "u1"): LogEvent {
        seq += 1
        return LogEvent(seq = seq, at = 1_000 + seq, actor = actor, kind = kind, issueKey = issueKey, payload = json(payload))
    }

    fun issueCreated(key: String = "ZIR-1", extra: String = "{}"): LogEvent =
        ev(Kind.ISSUE_CREATED, JsonObject(NEW_ISSUE + json(extra)).toString(), issueKey = key)

    fun withIssue(): Replica = applyEvents(Replica.EMPTY, listOf(issueCreated()))

    private companion object {
        val NEW_ISSUE = json(
            """{"project_id":"p1","number":1,"epic_id":null,"title":"First","description":"","status":"todo","assignee_id":null,"labels":[],"rank":"V"}""",
        )
    }
}

fun json(text: String): JsonObject = ZkJson.parseToJsonElement(text).jsonObject

fun Replica.issue(key: String = "ZIR-1"): Issue = issues.getValue(key)

const val HUMAN = "human"
const val AGENT = Member.KIND_AGENT

/** A member as the web's test files build one: named after its id unless the case names it. */
fun newMember(id: String, kind: String, name: String = id, revoked: Boolean = false): Member =
    Member(id = id, kind = kind, name = name, short = name, avatar = "X", role = "Member", createdAt = 0, revokedAt = if (revoked) 1 else null)

/** An issue as the web's test files build one: empty but for what the case is about. */
fun newIssue(
    key: String = "ZIR-1",
    status: String = IssueStatus.Todo.wire,
    rank: String = "V",
    projectId: String = "p",
    number: Long = 1,
    assigneeId: String? = null,
    epicId: String? = null,
    pausedBy: String? = null,
): Issue = Issue(
    key = key,
    projectId = projectId,
    number = number,
    epicId = epicId,
    title = key,
    status = status,
    assigneeId = assigneeId,
    rank = rank,
    creatorId = "h",
    createdAt = 0,
    updatedAt = 0,
    pausedBy = pausedBy,
    pausedAt = if (pausedBy != null) 1 else null,
)

fun newProject(id: String = "p", key: String = "ZIR", name: String = "Zirkular", ownerId: String? = null): Project =
    Project(id = id, key = key, name = name, nextNumber = 1, createdAt = 1, ownerId = ownerId)

fun newRecurrence(
    id: String = "rec1",
    projectId: String = "p",
    title: String = "Daily report",
    assigneeId: String? = null,
    tz: String = "Europe/Madrid",
    paused: Boolean = false,
    createdAt: Long = 900,
    updatedAt: Long = createdAt,
): Recurrence = Recurrence(
    id = id,
    projectId = projectId,
    text = "every weekday at 9",
    rule = "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR;BYHOUR=9;BYMINUTE=0",
    ruleKind = "rrule",
    sentence = "Every weekday at 09:00",
    tz = tz,
    startsAt = 900,
    template = RecurrenceTemplate(title = title, assigneeId = assigneeId),
    paused = paused,
    makerId = "u1",
    createdAt = createdAt,
    updatedAt = updatedAt,
)
