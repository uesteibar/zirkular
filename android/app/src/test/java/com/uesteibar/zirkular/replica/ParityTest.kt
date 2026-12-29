package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ZkJson
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The web's reducer and this one, on the same recorded log. `android/parity/seed.py` recorded the log and
 * the snapshot on a throwaway server; the web's `parity.test.ts` wrote `expected.json` from its reducer and
 * is held to it too. Both sides write the state the same way: no null member, keys in order, lists as they are.
 *
 * Not compared with the web: [Replica.comments], which only the phone keeps. The last test holds it to the
 * server's own snapshot instead.
 */
class ParityTest {
    private val dir = File("../parity")
    private val events = ZkJson.decodeFromString(ListSerializer(LogEvent.serializer()), read("recorded-log.json"))
    private val snapshot = ZkJson.decodeFromString(Snapshot.serializer(), read("recorded-snapshot.json"))
    private val expected = Json.parseToJsonElement(read("expected.json")).jsonObject

    private fun read(name: String) = File(dir, name).readText()

    /** False until `expected.json` is written again by a web reducer that keeps views. */
    private val webKeepsViews = VIEWS in expected.getValue("final").jsonObject

    private fun normal(r: Replica): JsonElement {
        val leftOut = if (webKeepsViews) setOf(PHONE_ONLY) else setOf(PHONE_ONLY, VIEWS)
        return normal(JsonObject(AllFields.encodeToJsonElement(Replica.serializer(), r).jsonObject - leftOut))
    }

    private fun digest(r: Replica): String =
        MessageDigest.getInstance("SHA-256").digest(canonical(normal(r)).toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun `the recorded log has every kind this build knows`() {
        assertEquals(Kind.KNOWN - NOT_RECORDED - OF_VIEWS, events.map { it.kind }.toSet() - OF_VIEWS)
    }

    @Test
    fun `after each event of the recorded log the state is the web's`() {
        val steps = expected.getValue("steps").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(steps.size, events.size)
        var state = Replica.EMPTY
        events.forEachIndexed { at, e ->
            state = applyEvent(state, e)
            assertEquals("after event ${at + 1} of ${events.size} (seq ${e.seq}, ${e.kind})", steps[at], digest(state))
        }
    }

    @Test
    fun `the whole recorded log reduces to the web's state`() {
        assertSameJson(expected.getValue("final"), normal(applyEvents(Replica.EMPTY, events)))
    }

    @Test
    fun `the recorded snapshot loads to the web's state`() {
        assertSameJson(expected.getValue("snapshot"), normal(fromSnapshot(snapshot)))
    }

    @Test
    fun `the comments kept from the log are the comments of the server's snapshot`() {
        val fromLog = applyEvents(Replica.EMPTY, events).comments
        assertTrue(fromLog.isNotEmpty())
        assertEquals(fromSnapshot(snapshot).comments, fromLog)
    }

    /** The first member that differs says more than two long texts. */
    private fun assertSameJson(want: JsonElement, got: JsonElement, path: String = "state") {
        if (want is JsonObject && got is JsonObject) {
            assertEquals("members of $path", want.keys, got.keys)
            want.forEach { (key, value) -> assertSameJson(value, got.getValue(key), "$path.$key") }
        } else if (want is JsonArray && got is JsonArray) {
            assertEquals("length of $path", want.size, got.size)
            want.forEachIndexed { at, value -> assertSameJson(value, got[at], "$path[$at]") }
        } else {
            assertEquals(path, canonical(want), canonical(got))
        }
    }

    private companion object {
        /**
         * The story makes a workspace and people join and leave it. Nothing else happens to one, and no project is
         * transferred.
         */
        val NOT_RECORDED = Kind.OF_WORKSPACE -
            setOf(Kind.WORKSPACE_CREATED, Kind.WORKSPACE_MEMBER_ADDED, Kind.WORKSPACE_MEMBER_REMOVED) +
            Kind.PROJECT_TRANSFERRED

        /** The story was recorded before saved views; [ViewsTest] has their events. */
        val OF_VIEWS = setOf(Kind.VIEW_CREATED, Kind.VIEW_UPDATED, Kind.VIEW_DELETED, Kind.VIEW_RESTORED)
        const val VIEWS = "views"

        /** What only the phone keeps. */
        const val PHONE_ONLY = "comments"

        val AllFields = Json { encodeDefaults = true; explicitNulls = false }

        fun normal(v: JsonElement): JsonElement = when (v) {
            is JsonArray -> JsonArray(v.map(::normal))
            is JsonObject -> JsonObject(v.filterValues { it !is JsonNull }.toSortedMap().mapValues { normal(it.value) })
            else -> v
        }

        fun quoted(s: String) = buildString {
            append('"')
            for (c in s) {
                when {
                    c == '"' || c == '\\' -> append('\\').append(c)
                    c.code < 0x20 -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    else -> append(c)
                }
            }
            append('"')
        }

        /** One spelling of a normal value, the same as the web test's `canonical`. */
        fun canonical(v: JsonElement): String = when (v) {
            is JsonNull -> "null"
            is JsonArray -> v.joinToString(",", "[", "]") { canonical(it) }
            is JsonObject -> v.entries.joinToString(",", "{", "}") { (k, value) -> "${quoted(k)}:${canonical(value)}" }
            is JsonPrimitive -> if (v.isString) quoted(v.content) else v.content
        }
    }
}
