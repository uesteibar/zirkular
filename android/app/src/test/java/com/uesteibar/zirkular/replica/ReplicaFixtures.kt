package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ZkJson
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
