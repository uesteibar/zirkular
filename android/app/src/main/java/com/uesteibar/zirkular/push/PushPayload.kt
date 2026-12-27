package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.ZkJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/** What the newest open item on an issue is, or that its due time came (wire section 4, `newest.kind`). */
enum class PushKind(val wire: String) {
    Request("request"),
    Mention("mention"),
    Reply("reply"),
    Due("due"),
}

/**
 * [actorId] finds the author's picture; a server from before it names none. [dueAt] is the moment of a reminder, and
 * only of a reminder, whose [actor] is empty.
 */
data class PushNewest(val kind: PushKind, val actor: String, val text: String, val actorId: String? = null, val dueAt: Long? = null)

/** Where a tap goes: the issue, or its one open request. */
sealed interface PushOpen {
    data class Issue(val key: String) : PushOpen
    data class Request(val id: String) : PushOpen
}

/** A decoded push (wire section 4). `workspace` is the slug; a server from before workspaces names none. */
sealed interface PushMessage {
    data class Show(
        val issue: String,
        val title: String,
        val count: Int,
        val alert: Boolean,
        val newest: PushNewest,
        val open: PushOpen,
        val workspace: String? = null,
    ) : PushMessage

    data class Clear(val issue: String, val workspace: String? = null) : PushMessage
}

object PushPayload {
    private const val VERSION = 1
    private const val TYPE_SHOW = "show"
    private const val TYPE_CLEAR = "clear"

    /** The message, or null for anything this build does not understand: an unknown version or type, or damage. */
    fun parse(text: String): PushMessage? {
        val root = runCatching { ZkJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        if (root.int("v") != VERSION) return null
        return when (root.text("type")) {
            TYPE_SHOW -> show(root)
            TYPE_CLEAR -> root.text("issue")?.let { PushMessage.Clear(it, root.text("workspace")) }
            else -> null
        }
    }

    private fun show(root: JsonObject): PushMessage.Show? {
        val newest = root.obj("newest") ?: return null
        val kind = PushKind.entries.firstOrNull { it.wire == newest.text("kind") } ?: return null
        val dueAt = if (kind == PushKind.Due) newest.long("due_at") ?: return null else null
        val open = root.obj("open")
        return PushMessage.Show(
            issue = root.text("issue") ?: return null,
            title = root.text("title") ?: return null,
            count = root.int("count") ?: return null,
            alert = root.bool("alert") ?: return null,
            newest = PushNewest(kind, newest.text("actor") ?: return null, newest.text("text") ?: return null, newest.text("actor_id"), dueAt),
            open = open?.text("request")?.let { PushOpen.Request(it) }
                ?: open?.text("issue")?.let { PushOpen.Issue(it) }
                ?: return null,
            workspace = root.text("workspace"),
        )
    }

    private fun JsonObject.prim(name: String): JsonPrimitive? = this[name] as? JsonPrimitive
    private fun JsonObject.text(name: String): String? = prim(name)?.takeIf { it.isString }?.content
    private fun JsonObject.int(name: String): Int? = prim(name)?.intOrNull
    private fun JsonObject.long(name: String): Long? = prim(name)?.longOrNull
    private fun JsonObject.bool(name: String): Boolean? = prim(name)?.booleanOrNull
    private fun JsonObject.obj(name: String): JsonObject? = (this[name] as? JsonElement) as? JsonObject
}
