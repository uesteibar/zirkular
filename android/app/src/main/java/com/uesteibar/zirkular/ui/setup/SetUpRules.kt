package com.uesteibar.zirkular.ui.setup

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Kind
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.activeMembers
import com.uesteibar.zirkular.replica.byRank
import com.uesteibar.zirkular.replica.isPersonal
import com.uesteibar.zirkular.replica.issuesOf
import com.uesteibar.zirkular.replica.sortedProjects
import com.uesteibar.zirkular.ui.shell.GetStartedMark
import com.uesteibar.zirkular.ui.shell.Person
import com.uesteibar.zirkular.ui.shell.myAgents
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/*
 * The first steps of a new workspace: who they are for, where the person is, what each row says, and when the app moves.
 * The web's rules line by line (web/src/shell/setup/rules.ts), held to the same cases: android/parity/set-up.json.
 */

@Serializable
enum class Way(val wire: String) {
    @SerialName("agent") Agent("agent"),
    @SerialName("self") Self("self"),
}

/** What the page at /start fixes (docs/start/): the title of the agent's own issue, and the question with its ids. */
private const val SET_UP_TITLE = "set up this workspace"
private const val RULE_TITLE = "should i pick up issues on my own?"
private const val YES = "yes"
private const val NO = "no"

/** The label of a claim that zk-auto made. Any other claim comes from a chat. */
private const val ZK_AUTO = "zk-auto"

/** An agent looks for its answer every 10 seconds. */
private const val SILENT_MS = 60_000L
private const val SETTING_UP_MS = 180_000L

/** An agent at work was never quiet for more than 2 minutes in real runs. */
private const val QUIET_MS = 180_000L

/** zk-auto looks for work every 2 minutes. */
private const val NOT_STARTED_MS = 300_000L

private const val ADD_ROW = 1
private const val RULE_ROW = 2
private const val FIRST_ROW = 3

/** Where the person can be, each with the row it belongs to; [End] is past the last one. */
enum class At(val row: Int) {
    Fork(0), Name(0), Paste(0),
    Look(ADD_ROW), Propose(ADD_ROW), Write(ADD_ROW), Ask1(ADD_ROW), Sent1(ADD_ROW), Adds(ADD_ROW),
    Board(RULE_ROW), Ask2(RULE_ROW), Sent2(RULE_ROW), Setup(RULE_ROW), Words(RULE_ROW),
    Todo(FIRST_ROW), Tell(FIRST_ROW), Work(FIRST_ROW), None(FIRST_ROW), Ask3(FIRST_ROW), Sent3(FIRST_ROW),
    End(4);

    val wire = name.lowercase()
}

/** What the web's panel explains. Past these its card takes over. */
private val IN_PANEL = setOf(At.Fork, At.Name, At.Paste, At.Look, At.Propose, At.Write, At.Ask1, At.Sent1)

/** What there is to see on the board. */
private val ON_BOARD = setOf(At.Board, At.Todo, At.Tell, At.End)

/** Where the steps say that the agent does something. */
private val AGENT_ACTS = setOf(At.Look, At.Propose, At.Adds, At.Board, At.Words)

/** Where the words change with the time. */
private val TIMED = AGENT_ACTS + setOf(At.Paste, At.Setup, At.Todo)

/** How a claim was labelled, which may be with nothing. */
data class ClaimedAs(val label: String?)

data class SetUp(
    val now: Long,
    /** Where the server is, for the lines to paste. */
    val address: String,
    val way: Way?,
    /** The first agent this person connected. */
    val agent: Member?,
    val project: Project?,
    /** The issue the agent made for itself: the first of its own. */
    val own: Issue?,
    /** The agent's other issues, by number, canceled ones left out. */
    val theirs: List<Issue>,
    /** Those the person wrote and nobody has yet, from the top of Backlog. */
    val written: List<Issue>,
    /** Whether it ever had an issue besides its own. */
    val added: Boolean,
    /** The question to answer now. */
    val open: AgentRequest? = null,
    /** The last answer, while nothing on the board shows that the agent has it. */
    val unheard: AgentRequest?,
    val picks: AgentRequest?,
    val rule: AgentRequest?,
    /** The last question they answered. */
    val last: AgentRequest?,
    /** The id of an answer that can still be taken back: nobody has it yet. */
    val held: String?,
    /** The label of its last claim on an issue of theirs; null before the first. */
    val claimedAs: ClaimedAs?,
    /** When something last happened between the two. */
    val lastSign: Long,
    /** Since when the first issue could have started. */
    val startable: Long = 0,
)

private object Block {
    const val MULTI = "multi"
    const val CHOICE = "choice"
}

private fun JsonElement.text(name: String): String? = ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonElement.list(name: String): List<JsonElement> = ((this as? JsonObject)?.get(name) as? JsonArray).orEmpty()

private fun blockOf(r: AgentRequest, type: String): JsonElement? = r.blocks.find { it.text("type") == type }
private fun valueOf(r: AgentRequest?, type: String): JsonElement? = r?.answer?.values?.values?.find { it.text("type") == type }
private fun titled(title: String?, wanted: String) = title?.trim()?.lowercase() == wanted
private val AgentRequest.answeredAt: Long get() = answer?.at ?: 0

/** "Should I pick up issues on my own?", by the ids of its options or by its title: an agent may change one of them. */
private fun isRule(r: AgentRequest): Boolean {
    val ids = blockOf(r, Block.CHOICE)?.list("options").orEmpty().map { it.text("id") }
    return titled(r.title, RULE_TITLE) || (YES in ids && NO in ids)
}

/** Whether [agent] did anything on the board after [answer] was given. */
private fun heard(r: Replica, agent: Member, answer: AgentRequest): Boolean {
    val since = answer.answeredAt
    if (r.history.values.any { events -> events.any { it.actor == agent.id && it.at > since } }) return true
    if (issuesOf(r).any { (it.creatorId == agent.id && it.createdAt > since) || claimOf(it, agent) > since }) return true
    if (r.requests.values.any { it.from == agent.id && it.createdAt > since }) return true
    // A snapshot does not say who changed the issue. Its history does, once it is here.
    val asked = r.issues[answer.issueKey] ?: return false
    return r.history[asked.key] == null && asked.updatedAt > since
}

/** When [agent] last renewed its claim on [issue]; 0 without one. */
private fun claimOf(issue: Issue, agent: Member): Long = issue.claim?.takeIf { it.member == agent.id }?.renewedAt ?: 0

private fun lastClaim(r: Replica, agent: Member, theirs: List<Issue>): ClaimedAs? {
    val logged = theirs.flatMap { r.history[it.key].orEmpty() }
        .filter { it.kind == Kind.ISSUE_CLAIMED && it.fields.text("member") == agent.id }
        .map { it.at to ClaimedAs(it.fields.text("label")) }
    val now = theirs.mapNotNull { it.claim }.filter { it.member == agent.id }.map { it.renewedAt to ClaimedAs(it.label) }
    return (logged + now).sortedBy { it.first }.lastOrNull()?.second
}

/** The last thing the agent did or was told. An edit by the person counts too: a snapshot does not say whose it was. */
private fun lastSign(r: Replica, agent: Member, project: Project?, answer: AgentRequest?): Long {
    val issues = issuesOf(r).filter { it.creatorId == agent.id || it.assigneeId == agent.id }
    val signs = listOf(agent.createdAt, project?.createdAt ?: 0, answer?.answeredAt ?: 0) +
        issues.map { it.updatedAt } +
        issues.map { claimOf(it, agent) } +
        r.requests.values.filter { it.from == agent.id }.map { it.createdAt } +
        r.history.values.flatten().filter { it.actor == agent.id }.map { it.at }
    return signs.max()
}

private fun movedTo(e: LogEvent): String? = e.fields["status"]?.text("to")

/** When [issue] went to Todo: by its history, or at the latest when it last changed. */
private fun inTodoSince(r: Replica, issue: Issue): Long =
    r.history[issue.key].orEmpty().lastOrNull { movedTo(it) == IssueStatus.Todo.wire }?.at ?: issue.updatedAt

private fun firstAgent(r: Replica, me: String): Member? = myAgents(r, Person(me, owner = true)).firstOrNull()

/** The first issue that the agent made. */
private fun ownIssue(issues: List<Issue>, agent: Member): Issue? = issues.filter { it.creatorId == agent.id }.minByOrNull { it.createdAt }

data class Reader(val me: String, val way: Way?, val now: Long, val address: String, val held: String? = null)

private class Asked(val pending: List<AgentRequest>, val answers: List<AgentRequest>, val last: AgentRequest?, val unheard: AgentRequest?)

/** What the agent asked the person: what is open, and what they answered, the oldest answer first. */
private fun asked(r: Replica, agent: Member?, reader: Reader): Asked {
    val asks = r.requests.values.filter { it.from == agent?.id && it.to == reader.me }
    val answers = asks.filter { it.state == AgentRequest.ANSWERED }.sortedBy { it.answeredAt }
    // A held answer has the time of this device, which may be behind that of the server.
    val last = answers.find { it.id == reader.held } ?: answers.lastOrNull()
    val unheard = last?.takeIf { it.id == reader.held || !heard(r, agent!!, it) }
    return Asked(asks.filter { it.state == AgentRequest.PENDING }, answers, last, unheard)
}

private class Work(val theirs: List<Issue>, val added: Boolean, val written: List<Issue>)

/** The issues besides the agent's own: those that are its work now, whether it ever had one, and those of nobody. */
private fun workOf(issues: List<Issue>, own: Issue?, agent: Member?, project: Project?): Work {
    val others = issues.filter { it.key != own?.key }.sortedBy { it.number }
    val ever = if (agent == null) emptyList() else others.filter { it.assigneeId == agent.id || it.creatorId == agent.id }
    return Work(
        theirs = ever.filter { it.assigneeId == agent?.id && it.status != IssueStatus.Canceled.wire },
        added = ever.isNotEmpty(),
        written = others.filter { it.projectId == project?.id && it.status == IssueStatus.Backlog.wire && it.assigneeId.isNullOrEmpty() }.sortedWith(byRank),
    )
}

/** The facts of the board that the steps are about. */
fun read(r: Replica, reader: Reader): SetUp {
    val agent = firstAgent(r, reader.me)
    val issues = issuesOf(r)
    val own = agent?.let { ownIssue(issues, it) }
    val project = r.projects[own?.projectId.orEmpty()] ?: sortedProjects(r).find { !isPersonal(it) }
    val work = workOf(issues, own, agent, project)
    val asked = asked(r, agent, reader)
    val onOwn = asked.answers.filter { it.issueKey == own?.key }
    val facts = SetUp(
        now = reader.now,
        address = reader.address,
        way = reader.way ?: wayTaken(agent, project),
        agent = agent,
        project = project,
        own = own,
        theirs = work.theirs,
        written = work.written,
        added = work.added,
        unheard = asked.unheard,
        picks = onOwn.find { blockOf(it, Block.MULTI) != null },
        rule = onOwn.lastOrNull(::isRule),
        last = asked.last,
        held = reader.held,
        claimedAs = agent?.let { lastClaim(r, it, work.theirs) },
        lastSign = agent?.let { lastSign(r, it, project, asked.last) } ?: 0,
    )
    val open = asked.pending.sortedWith(compareBy({ stepOf(facts, it) }, { it.createdAt })).firstOrNull()
    // What is in Todo before the set-up is ready waits for that.
    val startable = first(facts)?.let { maxOf(inTodoSince(r, it), own?.updatedAt ?: 0) } ?: 0
    return facts.copy(open = open, startable = startable)
}

/** The way that a device which does not know it can tell: the person made the project before the agent came, or the agent did. */
private fun wayTaken(agent: Member?, project: Project?): Way? = when {
    agent == null -> null
    project != null && project.createdAt < agent.createdAt -> Way.Self
    else -> Way.Agent
}

/** [began]: this phone keeps something of these steps. [mark]: what it keeps of the steps from before. */
data class ForWhom(val person: Person, val began: Boolean, val mark: GetStartedMark?)

/** Whether these steps are for the person: they own a workspace with nothing in it, or are in the middle of them. */
fun isSetUp(r: Replica, whom: ForWhom): Boolean {
    val me = whom.person.me
    if (!whom.person.owner) return false
    if (whom.began) return true
    val agent = firstAgent(r, me)
    if (agent != null && titled(ownIssue(issuesOf(r), agent)?.title, SET_UP_TITLE)) {
        return at(read(r, Reader(me, way = null, now = 0, address = ""))) != At.End
    }
    return whom.mark != GetStartedMark.Finished && activeMembers(r, Member.KIND_AGENT).isEmpty() && sortedProjects(r).none { !isPersonal(it) }
}

/** What the person chose; [Words] for what only the agent can read. */
enum class Chose { Yes, No, Words }

/** Null before they answered. */
fun chose(s: SetUp): Chose? {
    if (s.rule == null) return null
    return when (valueOf(s.rule, Block.CHOICE)?.text("option")) {
        YES -> Chose.Yes
        NO -> Chose.No
        else -> Chose.Words
    }
}

/** Whether the agent starts by itself: the answer says so, until its first claim shows how it really started. */
fun auto(s: SetUp): Boolean = if (s.claimedAs == null) chose(s) == Chose.Yes else s.claimedAs.label == ZK_AUTO

/** Whether its own issue is done: it asks nothing more about how it starts. */
private fun ready(s: SetUp) = s.own?.status == IssueStatus.Done.wire
private fun decided(s: SetUp) = chose(s) != null || ready(s)

private val AT_WORK = setOf(IssueStatus.InProgress.wire, IssueStatus.Waiting.wire, IssueStatus.InReview.wire)
private fun picked(s: SetUp) = valueOf(s.picks, Block.MULTI)?.list("options").orEmpty().isNotEmpty()

/** The issue of the last step: the first one that was started; before that, the one that is next. */
fun first(s: SetUp): Issue? {
    fun top(status: IssueStatus) = s.theirs.filter { it.status == status.wire }.sortedWith(byRank).firstOrNull()
    val started = s.theirs.find { it.status in AT_WORK || (it.status != IssueStatus.Done.wire && it.claim != null) }
    return started ?: (if (ready(s)) top(IssueStatus.Todo) else null) ?: top(IssueStatus.Backlog) ?: s.theirs.firstOrNull()
}

/** The row a question belongs to. What it asks does not matter: an agent asks what it needs. */
private fun stepOf(s: SetUp, r: AgentRequest): Int = when {
    r.issueKey != s.own?.key -> FIRST_ROW
    isRule(r) -> RULE_ROW
    s.theirs.isEmpty() || (s.picks == null && blockOf(r, Block.MULTI) != null) -> ADD_ROW
    else -> RULE_ROW
}

/** Before the agent is in. */
private fun atStart(s: SetUp): At? = when {
    s.agent == null && s.way == null -> At.Fork
    s.way == Way.Self && s.project == null -> At.Name
    s.agent == null -> At.Paste
    else -> null
}

/** Before it has an issue besides its own. */
private fun atIssues(s: SetUp): At = when {
    s.added -> At.None
    s.picks != null -> At.Adds
    s.way == Way.Self -> At.Write
    s.project != null -> At.Propose
    else -> At.Look
}

private val ASKS = mapOf(ADD_ROW to At.Ask1, RULE_ROW to At.Ask2, FIRST_ROW to At.Ask3)
private val SENDS = mapOf(ADD_ROW to At.Sent1, RULE_ROW to At.Sent2, FIRST_ROW to At.Sent3)

/** Where the person is. */
fun at(s: SetUp): At {
    atStart(s)?.let { return it }
    if (decided(s) && s.theirs.any { it.status == IssueStatus.Done.wire }) return At.End
    if (s.open != null) return ASKS.getValue(stepOf(s, s.open))
    if (s.unheard != null) return if (s.unheard.id == s.picks?.id) At.Sent1 else SENDS.getValue(stepOf(s, s.unheard))
    if (s.theirs.isEmpty()) return atIssues(s)
    return if (decided(s)) atFirst(s) else At.Board
}

/** On the way to the first one done. */
private fun atFirst(s: SetUp): At {
    val status = first(s)?.status
    return when {
        status in AT_WORK -> At.Work
        chose(s) == Chose.Words && s.claimedAs == null -> At.Words
        !auto(s) -> At.Tell
        status == IssueStatus.Todo.wire && ready(s) -> At.Todo
        else -> At.Setup
    }
}

private const val GO_ON = "I answered in Zirkular. Go on."
fun nameOf(s: SetUp): String = s.agent?.name ?: "your agent"
fun isSilent(s: SetUp): Boolean = s.unheard != null && s.now - s.unheard.answeredAt > SILENT_MS

/** Whether the agent stopped, as far as the board can tell, where the steps would say that it does something. */
fun isQuiet(s: SetUp, where: At): Boolean = where in AGENT_ACTS && s.now - s.lastSign > QUIET_MS

/** Whether what the steps say depends on the time. */
fun isTimed(s: SetUp, where: At): Boolean = s.unheard != null || where in TIMED

/** The page that tells an agent how to set up the workspace. */
fun startPage(address: String, code: String, way: Way?): String = "$address/start/$code${if (way == Way.Self) "/self" else ""}"

/** Stands where the code is, for an agent that has joined. */
private const val JOINED = "again"

data class Quiet(val title: String, val text: String, val line: String)

/** What a quiet agent gets: the words for the person, and the line for its chat. */
fun quiet(s: SetUp) = Quiet(
    title = "Nothing new from ${nameOf(s)} for 3 minutes",
    text = "Look at its chat: it may wait for you there. If it stopped, paste this:",
    line = "Go on with my Zirkular set-up: read ${startPage(s.address, JOINED, s.way)} and do what is left. You have joined already.",
)

/** What a tap on a row leads to. */
sealed interface Opens {
    data object Panel : Opens
    data object Board : Opens
    data class Request(val id: String) : Opens
    data class Issue(val id: String) : Opens
}

enum class RowState { Done, Next, Busy, Todo }

data class Row(
    val state: RowState,
    val text: String = "",
    /** What happens now. */
    val detail: String? = null,
    /** A line to paste in the agent's chat. */
    val copy: String? = null,
    val opens: Opens? = null,
)

private fun next(detail: String? = null, copy: String? = null, opens: Opens? = null) = Row(RowState.Next, detail = detail, copy = copy, opens = opens)
private fun busy(detail: String, opens: Opens? = null) = Row(RowState.Busy, detail = detail, opens = opens)

private fun sent(s: SetUp): Row {
    if (!isSilent(s)) return busy("Your answer is sent.")
    return next("${nameOf(s)} has not reacted to your answer yet. Paste this in its chat:", copy = GO_ON)
}

/** Whether the set-up on the agent's computer takes longer than it should. */
fun isSetUpLate(s: SetUp): Boolean = s.rule != null && s.now - s.rule.answeredAt > SETTING_UP_MS

private fun settingUp(s: SetUp, startIt: String): Row {
    val agent = nameOf(s)
    if (isSetUpLate(s)) return next("Still not ready? Look at $agent’s chat. Or paste this there to start without it:", copy = startIt)
    return next("Allow the set-up in $agent’s chat. It may ask there to run a few commands.")
}

private fun starts(s: SetUp, key: String, startIt: String): Row {
    if (first(s)?.claim != null || s.now - s.startable <= NOT_STARTED_MS) return busy("${nameOf(s)} starts $key within 2 minutes.", Opens.Board)
    return next("${nameOf(s)} has not started $key yet. Its computer may be off or asleep. To start it now, paste this in its chat:", copy = startIt)
}

/** What the row of [where] says. */
private fun now(s: SetUp, where: At): Row {
    if (isQuiet(s, where)) return quiet(s).let { next("${it.title}. ${it.text}", copy = it.line) }
    val agent = nameOf(s)
    val key = first(s)?.key.orEmpty()
    val startIt = "Work on $key in Zirkular"
    fun inInbox(detail: String) = next(detail, opens = s.open?.let { Opens.Request(it.id) })
    return when (where) {
        At.Fork, At.Name, At.Paste, At.Write, At.End -> next(opens = Opens.Panel)
        At.Look -> busy("$agent looks at what you are working on.")
        At.Propose -> busy("$agent writes its proposals.")
        At.Ask1 -> inInbox("$agent asks you in your Inbox.")
        At.Sent1, At.Sent2 -> sent(s)
        At.Adds -> busy(if (picked(s)) "$agent puts them on the board." else "$agent read your answer. If it needs more, it asks in its chat.")
        At.Board -> busy("$agent checks if its computer can do this.")
        // With the issues their own, this is the first question they see.
        At.Ask2 -> inInbox("$agent asks you in your Inbox.${if (s.way == Way.Self) " That is the only place you have to watch." else ""}")
        At.Setup -> settingUp(s, startIt)
        At.Words -> busy("$agent read your answer. Its chat says what it does next.")
        At.Todo -> starts(s, key, startIt)
        At.Tell -> next("${cannotStart(s)}To start $key, paste this in $agent’s chat:", copy = startIt)
        At.Work -> busy(atWork(s, key), Opens.Issue(key))
        At.None -> next("$agent has no issue now. Assign one to it.", opens = Opens.Board)
        At.Ask3 -> inInbox("$agent asks: ${s.open?.title}")
        At.Sent3 -> if (auto(s)) busy("$agent gets your answer within 2 minutes.") else sent(s)
    }
}

/** Why the person starts the work, when they never chose to. */
fun cannotStart(s: SetUp): String = if (chose(s) != null) "" else "${nameOf(s)} cannot start issues by itself on its computer. "

private fun atWork(s: SetUp, key: String) =
    if (first(s)?.status == IssueStatus.Waiting.wire) "$key waits for something. The issue says for what." else "${nameOf(s)} works on $key. If it needs you, it asks in your Inbox."

/** The names of the four steps. They are true for any kind of issue; what happens now is in the detail. */
fun steps(s: SetUp): List<String> = listOf("Connect your agent", "Add your first issues", "Should ${nameOf(s)} pick up issues on its own?", "Get the first one done")

/** The third step by its answer, once it is behind them. */
private fun ruleName(s: SetUp) = if (auto(s)) "${nameOf(s)} picks up issues itself" else "You tell ${nameOf(s)} when to start"

/** The four rows. A step before the one to do now can be open still, when the agent took another order. */
fun rows(s: SetUp): List<Row> {
    val where = at(s)
    val current = where.row
    val names = steps(s).mapIndexed { n, name -> if (n == RULE_ROW && current > RULE_ROW && decided(s)) ruleName(s) else name }
    val isDone = listOf(s.agent != null, s.added, decided(s), where == At.End)
    val waits = where == At.Board && s.theirs.all { it.status == IssueStatus.Backlog.wire }
    return names.mapIndexed { n, name ->
        when {
            n == current -> now(s, where).copy(text = name)
            n < current && isDone[n] -> Row(RowState.Done, name, detail = if (waits && n == ADD_ROW) "They wait in Backlog, assigned to ${nameOf(s)}. Nothing starts from there." else null)
            else -> Row(RowState.Todo, name)
        }
    }
}

/** What stays true for all work after the first. */
fun after(s: SetUp): String =
    "To give ${nameOf(s)} more work, assign an issue to it and ${if (auto(s)) "put it in Todo" else "tell it in its chat"}. When it needs you, it asks in your Inbox."

/** [last]: the step this phone saw last, null on its first look: what happened before it moves nothing. */
data class Seen(val last: String?, val folded: Boolean)

data class Moves(val seen: String, val fold: Boolean, val board: Boolean)

/**
 * The two moves of the app, each caused by an answer of the person. Once the first one is out, the web's panel folds into
 * its card. And after an answer the board opens, if the caller finds an Inbox with nothing open in it. Own words to the
 * first question wait for the first issue: only the agent can read them.
 */
fun step(s: SetUp, before: Seen): Moves {
    val where = at(s)
    val out = s.unheard?.takeIf { it.id != s.held && (where != At.Sent1 || picked(s)) }
    val seen = out?.id ?: where.wire
    return Moves(
        seen = seen,
        fold = !before.folded && (out != null || where !in IN_PANEL),
        board = before.last != null && seen != before.last && s.last != null && (out != null || where in ON_BOARD),
    )
}
