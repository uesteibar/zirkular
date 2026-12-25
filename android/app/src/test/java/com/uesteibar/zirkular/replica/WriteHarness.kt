package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.ui.pickers.PropertyActions
import com.uesteibar.zirkular.ui.pickers.Toaster
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.builtins.ListSerializer

const val ME = "m_ada"
const val SOMEONE = "m_jon"
const val A_MINUTE = 60_000L

/** An event of project `p1` at [seq]. */
fun logged(seq: Long, kind: String, key: String?, payload: String = "{}", actor: String = ME) =
    LogEvent(seq = seq, at = seq * 1_000, actor = actor, kind = kind, issueKey = key, payload = json(payload))

fun changedField(field: String, from: String?, to: String?): String {
    fun text(v: String?) = v?.let { "\"$it\"" } ?: "null"
    return """{"$field":{"from":${text(from)},"to":${text(to)}}}"""
}

fun movedTo(seq: Long, key: String, from: String, to: String, actor: String = ME) =
    logged(seq, Kind.ISSUE_UPDATED, key, changedField("status", from, to), actor)

fun ranked(seq: Long, key: String, rank: String, actor: String = ME) =
    logged(seq, Kind.ISSUE_RANKED, key, """{"rank":"$rank"}""", actor)

/** `ACME-<number>` made in project `p1`. */
fun made(seq: Long, number: Int, status: String = "todo", rank: String = "V$number", title: String = "Issue $number", actor: String = ME) = logged(
    seq, Kind.ISSUE_CREATED, "ACME-$number",
    """{"project_id":"p1","number":$number,"epic_id":null,"title":"$title","description":"","status":"$status","assignee_id":null,"labels":[],"rank":"$rank"}""",
    actor,
)

fun answerWith(vararg events: LogEvent): String =
    """{"events":${ZkJson.encodeToString(ListSerializer(LogEvent.serializer()), events.toList())}}"""

fun answerWith(issue: Issue, vararg events: LogEvent): String =
    """{"issue":${ZkJson.encodeToString(Issue.serializer(), issue)},${answerWith(*events).drop(1)}"""

/** The app over a stream and a server that say something only when the test does. The log has come to [log]'s end. */
@OptIn(ExperimentalCoroutinesApi::class)
class WriteHarness(private val scope: TestScope, log: List<LogEvent>) {
    private val live = Channel<StreamItem>(Channel.UNLIMITED)
    private val base = applyEvents(Replica.EMPTY, listOf(logged(0, Kind.PROJECT_CREATED, null, PROJECT)) + log).let { r ->
        r.copy(
            members = r.members +
                (ME to Member(id = ME, kind = "human", name = "Ada", short = "ada", avatar = "AD")) +
                (SOMEONE to Member(id = SOMEONE, kind = "human", name = "Jon", short = "jon", avatar = "JO")),
        )
    }
    val http = FakeHttp()

    /** What a snapshot read again would say. */
    var snapshot = Snapshot(seq = 0)
    val store = ReplicaStore(
        object : ReplicaBackend {
            override suspend fun snapshot(credentials: Credentials) = snapshot
            override suspend fun me(credentials: Credentials) = Unit
            override suspend fun issueHistory(credentials: Credentials, key: String) = emptyList<LogEvent>()
        },
        object : SyncStream {
            override fun follow(credentials: Credentials, after: Long): Flow<StreamItem> = flow {
                emit(StreamItem.Opened)
                for (item in live) emit(item)
                awaitCancellation()
            }
        },
        object : ReplicaCache {
            override suspend fun load(key: ReplicaKey): Replica = base
            override suspend fun save(key: ReplicaKey, replica: Replica) = Unit
            override suspend fun drop(key: ReplicaKey) = Unit
            override suspend fun clear() = Unit
        },
        scope.backgroundScope,
    )
    val writes = ReplicaWrites(store, ZirkularApi(http))

    class Toast(val message: String, val undo: (() -> Unit)?)
    val toasts = mutableListOf<Toast>()
    val toaster = object : Toaster {
        override fun show(message: String, undo: (() -> Unit)?) {
            toasts += Toast(message, undo)
        }
    }
    val properties = PropertyActions(writes, toaster, scope.backgroundScope)

    init {
        store.start(StoredSession("http://acme.test", "zkd_tok", store.state.value.view.members[ME] ?: base.members.getValue(ME)))
        scope.runCurrent()
    }

    val view: Replica get() = store.state.value.view
    val overlays: List<Overlay> get() = store.state.value.overlays

    /** The requests that went out, as `METHOD path body`. */
    val sent: List<String> get() = http.sent.map { it.toString() }

    fun status(key: String = "ACME-1") = view.issues[key]?.status
    fun shown(key: String = "ACME-1") = key in view.issues
    fun column(status: String) = view.issues.values.filter { it.status == status }.sortedWith(byRank).map { it.key }

    /** Every order the column of [status] has on screen from now on, without the repeats. */
    fun orders(status: String): List<List<String>> {
        val seen = mutableListOf<List<String>>()
        scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
            store.state.collect { column(status).let { if (it != seen.lastOrNull()) seen += it } }
        }
        return seen
    }

    /** One batch from the stream. */
    fun receive(vararg events: LogEvent) {
        live.trySend(StreamItem.Events(events.toList()))
        scope.runCurrent()
    }

    fun later(ms: Long) {
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    /** Runs a write as far as it goes without the server. */
    fun <T> start(write: suspend ReplicaWrites.() -> T): Deferred<T> =
        scope.backgroundScope.async { writes.write() }.also { scope.runCurrent() }

    /** Answers the [n]th request that went out, from 0. */
    fun answer(n: Int, body: String = answerWith(), code: Int = 200) {
        http.sent[n].answer(body, code)
        scope.runCurrent()
    }

    fun refuse(n: Int, status: Int, code: String, message: String) {
        http.sent[n].refuse(status, code, message)
        scope.runCurrent()
    }

    fun undo(n: Int = toasts.lastIndex) {
        toasts[n].undo!!()
        scope.runCurrent()
    }

    private companion object {
        const val PROJECT = """{"id":"p1","key":"ACME","name":"Acme"}"""
    }
}
