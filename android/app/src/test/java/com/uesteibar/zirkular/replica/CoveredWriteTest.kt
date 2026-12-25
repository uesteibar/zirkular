package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.session.StoredSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

/** A write whose event is in the log before its answer shows once. */
@OptIn(ExperimentalCoroutinesApi::class)
class CoveredWriteTest {
    private val ada = Member(id = "m_ada", kind = "human", name = "Ada", short = "ada", avatar = "AD")

    private fun event(seq: Long, kind: String, payload: JsonObject, key: String = KEY) =
        LogEvent(seq = seq, at = seq * 1_000, actor = ada.id, kind = kind, issueKey = key, payload = payload)

    private fun createdPayload(title: String) = buildJsonObject {
        put("project_id", "p1")
        put("number", 1)
        put("title", title)
        put("description", "")
        put("status", "todo")
        put("labels", buildJsonArray { })
        put("rank", "V")
    }

    private fun comment(body: String) = event(
        LOCAL_SEQ,
        Kind.COMMENT_CREATED,
        buildJsonObject {
            put("id", "local-1")
            put("body", body)
        },
    )

    private fun logged(seq: Long, body: String) = event(
        seq,
        Kind.COMMENT_CREATED,
        buildJsonObject {
            put("id", "c$seq")
            put("body", body)
        },
    )

    private fun change(vararg fields: Pair<String, String>) = buildJsonObject {
        for ((field, to) in fields) put(field, buildJsonObject { put("from", "before"); put("to", to) })
    }

    private inner class Harness(private val scope: TestScope) {
        private val live = Channel<StreamItem>(Channel.UNLIMITED)
        var history: List<LogEvent> = emptyList()
        val store = ReplicaStore(
            object : ReplicaBackend {
                override suspend fun snapshot(credentials: Credentials) = Snapshot(seq = 0)
                override suspend fun me(credentials: Credentials) = Unit
                override suspend fun issueHistory(credentials: Credentials, key: String) = history
            },
            object : SyncStream {
                override fun follow(credentials: Credentials, after: Long): Flow<StreamItem> = flow {
                    emit(StreamItem.Opened)
                    for (item in live) emit(item)
                    awaitCancellation()
                }
            },
            object : ReplicaCache {
                override suspend fun load(key: ReplicaKey): Replica? = null
                override suspend fun save(key: ReplicaKey, replica: Replica) = Unit
                override suspend fun drop(key: ReplicaKey) = Unit
                override suspend fun clear() = Unit
            },
            scope.backgroundScope,
        )

        init {
            store.start(StoredSession("http://example.test", "zkd_tok", ada))
            scope.runCurrent()
            receive(event(1, Kind.ISSUE_CREATED, createdPayload("First")))
        }

        fun receive(vararg events: LogEvent) {
            live.trySend(StreamItem.Events(events.toList()))
            scope.runCurrent()
        }

        /** A write whose answer waits for the test. */
        fun held(vararg local: LogEvent): Held {
            val answer = CompletableDeferred<List<LogEvent>>()
            val done = scope.backgroundScope.async { store.commit(local.toList()) { WrittenOutcome(Unit, answer.await()) } }
            scope.runCurrent()
            return Held(answer) { scope.runCurrent(); done }
        }

        /** What the issue's activity list shows: comment bodies and the values each line wrote. */
        fun lines(key: String = KEY) = store.state.value.view.history[key].orEmpty().filter { it.seq != 1L }.map { e ->
            val p = e.payload.jsonObject
            p["body"]?.jsonPrimitive?.content
                ?: p["title"]?.let { if (it is JsonPrimitive) "created ${it.content}" else null }
                ?: p.entries.joinToString(",") { (field, c) -> "$field=${c.jsonObject["to"]!!.jsonPrimitive.content}" }
        }
    }

    private class Held(private val answer: CompletableDeferred<List<LogEvent>>, private val run: () -> Unit) {
        fun answer(vararg events: LogEvent) {
            answer.complete(events.toList())
            run()
        }

        fun refuse() {
            answer.completeExceptionally(ApiException(422, "invalid", "nope"))
            run()
        }
    }

    @Test
    fun aCommentShowsOnceBeforeWhileAndAfterTheAnswer() = runTest {
        val h = Harness(this)
        val write = h.held(comment(" hello "))
        assertEquals(listOf(" hello "), h.lines())
        h.receive(logged(2, "hello"))
        assertEquals(listOf("hello"), h.lines())
        assertEquals(1, h.store.state.value.view.comments[KEY]!!.size)
        write.answer(logged(2, "hello"))
        assertEquals(listOf("hello"), h.lines())
    }

    @Test
    fun aStatusChangeShowsOnce() = runTest {
        val h = Harness(this)
        val write = h.held(event(LOCAL_SEQ, Kind.ISSUE_UPDATED, change("status" to "done")))
        h.receive(event(2, Kind.ISSUE_UPDATED, change("status" to "done")))
        assertEquals(listOf("status=done"), h.lines())
        write.answer(event(2, Kind.ISSUE_UPDATED, change("status" to "done")))
        assertEquals(listOf("status=done"), h.lines())
    }

    @Test
    fun itShowsOnceWhenTheAnswerComesFirst() = runTest {
        val h = Harness(this)
        h.held(comment("hello")).answer(logged(2, "hello"))
        assertEquals(listOf("hello"), h.lines())
        h.receive(logged(2, "hello"))
        assertEquals(listOf("hello"), h.lines())
    }

    @Test
    fun twoEqualCommentsShowAsTwoAtEveryMoment() = runTest {
        val h = Harness(this)
        val first = h.held(comment("+1"))
        val second = h.held(comment("+1"))
        val two = listOf("+1", "+1")
        assertEquals(two, h.lines())
        h.receive(logged(2, "+1"))
        assertEquals(two, h.lines())
        second.answer(logged(3, "+1"))
        assertEquals(two, h.lines())
        first.answer(logged(2, "+1"))
        assertEquals(two, h.lines())
        h.receive(logged(3, "+1"))
        assertEquals(two, h.lines())
    }

    @Test
    fun anEarlierEqualCommentIsNotTakenForTheNewOne() = runTest {
        val h = Harness(this)
        h.receive(logged(2, "+1"))
        h.held(comment("+1"))
        assertEquals(listOf("+1", "+1"), h.lines())
    }

    @Test
    fun aRefusedCommentStaysOut() = runTest {
        val h = Harness(this)
        val write = h.held(comment("hello"))
        h.receive(logged(2, "other"))
        assertEquals(listOf("other", "hello"), h.lines())
        write.refuse()
        assertEquals(listOf("other"), h.lines())
    }

    @Test
    fun itShowsOnceWhenTheHistoryFetchBringsItBeforeTheStream() = runTest {
        val h = Harness(this)
        h.held(comment("hello"))
        h.history = listOf(logged(2, "hello"))
        h.store.loadHistory(KEY)
        assertEquals(listOf("hello"), h.lines())
        h.receive(logged(2, "hello"))
        assertEquals(listOf("hello"), h.lines())
    }

    @Test
    fun oneChangeLoggedAsTwoEventsShowsEachFieldOnce() = runTest {
        val h = Harness(this)
        h.held(event(LOCAL_SEQ, Kind.ISSUE_UPDATED, change("status" to "done", "complexity" to "s")))
        h.receive(event(2, Kind.ISSUE_UPDATED, change("status" to "done")))
        assertEquals(listOf("status=done", "complexity=s"), h.lines())
        h.receive(event(3, Kind.ISSUE_UPDATED, change("complexity" to "s")))
        assertEquals(listOf("status=done", "complexity=s"), h.lines())
    }

    @Test
    fun theUndoOfAWriteInFlightShowsItsResult() = runTest {
        val h = Harness(this)
        val answer = CompletableDeferred<List<LogEvent>>()
        val sent = async {
            h.store.commit(listOf(event(LOCAL_SEQ, Kind.ISSUE_UPDATED, change("status" to "done")))) {
                WrittenOutcome(Unit, answer.await())
            }
        }
        runCurrent()
        backgroundScope.async {
            h.store.commitAfter<Unit>({ sent.await() }, listOf(event(LOCAL_SEQ, Kind.ISSUE_UPDATED, change("status" to "todo")))) {
                awaitCancellation()
            }
        }
        h.receive(event(2, Kind.ISSUE_UPDATED, change("status" to "done")))
        assertEquals(listOf("status=done", "status=todo"), h.lines())
        answer.complete(listOf(event(2, Kind.ISSUE_UPDATED, change("status" to "done"))))
        runCurrent()
        assertEquals(listOf("status=done", "status=todo"), h.lines())
    }

    @Test
    fun aNewIssueShowsOnceUnderWhateverKeyTheServerGaveIt() = runTest {
        val h = Harness(this)
        h.held(event(LOCAL_SEQ, Kind.ISSUE_CREATED, createdPayload(" New "), key = "ZIR-9"))
        h.receive(event(2, Kind.ISSUE_CREATED, createdPayload("New"), key = "ZIR-2"))
        assertEquals(setOf("ZIR-1", "ZIR-2"), h.store.state.value.view.issues.keys)
    }

    @Test
    fun theOtherWritesShowOneLineToo() = runTest {
        fun payload(vararg values: Pair<String, String>) = buildJsonObject { for ((k, v) in values) put(k, v) }
        val link = payload("kind" to "blocks", "from" to KEY, "to" to "ZIR-2")
        val request = payload("id" to "q1")
        val writes = listOf(
            Triple(Kind.ISSUE_PAUSED, payload(), payload("reason" to "x")),
            Triple(Kind.ISSUE_RESUMED, payload(), payload()),
            Triple(Kind.ISSUE_RELEASED, payload("reason" to "released"), payload("reason" to "released")),
            Triple(Kind.ISSUE_LINKED, link, link),
            Triple(
                Kind.ISSUE_UNLINKED,
                payload("kind" to "relates", "from" to KEY, "to" to "ZIR-2"),
                payload("kind" to "relates", "from" to "ZIR-2", "to" to KEY),
            ),
            Triple(Kind.REQUEST_ANSWERED, request, request),
            Triple(Kind.REQUEST_REOPENED, request, request),
        )
        val h = Harness(this)
        writes.forEachIndexed { i, (kind, local, real) ->
            val write = h.held(event(LOCAL_SEQ, kind, local))
            h.receive(event(i + 2L, kind, real))
            assertEquals(kind, 1, h.store.state.value.view.history[KEY]!!.count { it.kind == kind })
            // The next one goes out, and can be in the log, once this one has its answer.
            write.answer(event(i + 2L, kind, real))
        }
    }

    private companion object {
        const val KEY = "ZIR-1"
    }
}
