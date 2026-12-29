package com.uesteibar.zirkular.ui.setup

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import java.io.File
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The one list of cases for the first steps, which the web runs too. */
internal object Boards {
    val list: JsonObject = ZkJson.parseToJsonElement(File("../parity/set-up.json").readText()).jsonObject
    val reader = list.getValue("reader").jsonPrimitive.content
    val address = list.getValue("address").jsonPrimitive.content
    private val parts = list.getValue("parts").jsonObject

    fun cases(name: String): List<JsonObject> = list.getValue(name).jsonArray.map { it.jsonObject }

    fun of(vararg names: String): Replica = of(names.toList())

    /** A board, put together from the named parts of the list. */
    fun of(names: List<String>): Replica {
        val used = names.map { parts.getValue(it).jsonObject }
        fun <T> all(kind: String, shape: KSerializer<T>, defaults: String): List<T> {
            val base = ZkJson.parseToJsonElement(defaults).jsonObject
            return used.flatMap { it[kind]?.jsonArray.orEmpty() }.map { ZkJson.decodeFromJsonElement(shape, JsonObject(base + numbered(it.jsonObject))) }
        }
        return Replica(
            members = all("members", Member.serializer(), """{"short":"","avatar":"orbit"}""").associateBy { it.id },
            projects = all("projects", Project.serializer(), """{"next_number":1}""").associateBy { it.id },
            issues = all("issues", Issue.serializer(), "{}").associateBy { it.key },
            requests = all("requests", AgentRequest.serializer(), "{}").associateBy { it.id },
            history = all("history", LogEvent.serializer(), """{"seq":1}""").groupBy { it.issueKey!! },
        )
    }

    /** With what the list leaves out of an issue: its number, and the ends of its claim. */
    private fun numbered(thing: Map<String, JsonElement>): Map<String, JsonElement> {
        val number = thing["key"]?.jsonPrimitive?.content?.substringAfter('-', "")?.takeIf { it.isNotEmpty() } ?: return thing
        val claim = thing["claim"] as? JsonObject
        val whole = claim?.let { JsonObject(ZkJson.parseToJsonElement("""{"session":"s","expires_at":9000000}""").jsonObject + it) }
        return thing + ("number" to ZkJson.parseToJsonElement(number)) + (whole?.let { mapOf("claim" to it) }.orEmpty())
    }
}
