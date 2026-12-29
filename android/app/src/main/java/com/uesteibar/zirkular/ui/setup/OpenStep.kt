package com.uesteibar.zirkular.ui.setup

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.uesteibar.zirkular.api.ConnectCode
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.members.copyToClipboard
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the steps need of the app. [writeScope] outlives the page. */
class SetUpTools(
    /** What the page calls the person. */
    val name: String,
    val actions: SetUpActions,
    val writeScope: CoroutineScope,
    val makeCode: suspend () -> ConnectCode,
    val canWrite: Boolean,
    /** Why they cannot, where the page has to say it. */
    val writeNote: String?,
    val onToast: (String) -> Unit,
)

internal fun titleOf(on: Steps.On): String = when (on.where) {
    At.Name -> "What are you working on?"
    At.Paste -> "Send this to your agent"
    At.Write -> "What needs doing?"
    At.Ask1 -> "Pick your first issues"
    else -> on.next
}

/** Whether they can choose the other way still: nothing of this one is out. */
internal fun canGoBack(on: Steps.On, kept: Kept?): Boolean = on.where == At.Name || (on.where == At.Paste && kept?.sharedAt == null)

/** What the step to do now shows under its name. */
@Composable
internal fun OpenStep(on: Steps.On, row: Row, first: FirstSteps, tools: SetUpTools, go: SetUpGo) {
    val agent = nameOf(on.s)
    val body = Modifier.padding(top = 6.dp)
    if (isQuiet(on.s, on.where)) return Now(on, row, tools, go)
    when (on.where) {
        At.Name -> NameStep(tools)
        At.Paste -> LineStep(first, tools)
        At.Write -> WriteStep(on.s, tools)
        At.Look -> {
            Words("$agent is here. First it looks at what you are working on. If it cannot tell, it asks you in its chat.", body, strong = agent)
            Wait("$agent looks around", Modifier.padding(top = 16.dp))
        }
        At.Ask1 -> {
            Words("$agent has a question for you. When an agent needs you, it asks in your Inbox. That is the only place you have to watch.", body, strong = "Inbox")
            Do("Open Inbox", go::inbox)
        }
        At.Setup -> if (row.copy != null) Now(on, row, tools, go) else Words("Allow the set-up in $agent’s chat, on your computer. It may ask there to run a few commands.", body.padding(bottom = 16.dp))
        At.Tell -> Now(on, row.copy(detail = "${cannotStart(on.s)}To start ${first(on.s)?.key}, write this in $agent’s chat:"), tools, go)
        else -> Now(on, row, tools, go)
    }
}

@Composable
private fun Do(label: String, onClick: () -> Unit, enabled: Boolean = true, busy: Boolean = false) =
    ZkButton(label, onClick, Modifier.fillMaxWidth().padding(top = 16.dp), enabled = enabled, busy = busy)

/** What the row says, in the words of the rules, with its line or the page it leads to. */
@Composable
private fun Now(on: Steps.On, row: Row, tools: SetUpTools, go: SetUpGo) {
    val context = LocalContext.current
    val detail = row.detail.orEmpty()
    if (row.state == RowState.Busy) Wait(detail, Modifier.padding(top = 8.dp)) else Words(detail, Modifier.padding(top = 6.dp))
    row.copy?.let { line -> LineToSend(line, onShare = { share(context, it) }, onCopy = { copyLine(context, it, tools.onToast) }) }
    when (val to = row.opens) {
        is Opens.Request -> Do("Open the question", { go.question(to.id) })
        is Opens.Issue -> Do("Open ${to.id}", { go.issue(to.id) })
        Opens.Board -> Do("Open the project", { go.project(on.s.project) })
        Opens.Panel, null -> Unit
    }
}

@Composable
private fun NameStep(tools: SetUpTools) {
    var name by rememberSaveable { mutableStateOf("") }
    var isSending by remember { mutableStateOf(false) }
    var isRefused by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val canSend = name.isNotBlank() && !isSending && tools.canWrite
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun send() {
        if (!canSend) return
        isSending = true
        tools.writeScope.launch {
            // Taken, the next step is here and this one is gone.
            isRefused = !tools.actions.nameProject(name.trim())
            isSending = false
        }
    }
    Words("Name what you work on. It becomes your first project: a place for the issues that belong together.", Modifier.padding(top = 6.dp, bottom = 16.dp))
    StepField(name, { name = it }, label = "Project name", onSend = ::send, Modifier.focusRequester(focus), placeholder = "Ortega Bikes")
    if (isRefused) Fine("Zirkular did not take this name. Try another one.")
    ZkWriteDisabledNote(tools.writeNote, Modifier.padding(top = 12.dp))
    ZkButton("Continue", ::send, Modifier.fillMaxWidth().padding(top = 12.dp), enabled = canSend || isSending, busy = isSending)
}

@Composable
private fun LineStep(first: FirstSteps, tools: SetUpTools) {
    val context = LocalContext.current
    val kept = first.phone.mine
    val code = rememberLineCode(first, tools)
    val isShared = kept?.sharedAt != null
    val line = kept?.code?.takeIf { kept.until > first.replica.now() }?.let { lineFor(first.phone.key.server, it, first.on?.s?.way) }
    fun sent() {
        first.keep { copy(sharedAt = first.replica.now()) }
        first.card.offer()
    }
    Words(
        if (code.isRenewed && !isShared) "The first line ran out. This is a new one: send it again, and paste it in your agent’s chat."
        else "It works on a computer, so send this line there, for example in a message to yourself. Then paste it in your agent’s chat.",
        Modifier.padding(top = 6.dp),
    )
    if (line == null && code.hasFailed) return NoLine(code)
    LineToSend(
        line,
        onShare = {
            share(context, it)
            sent()
        },
        onCopy = { if (copyLine(context, it, tools.onToast)) sent() },
        making = "Making your line…",
    )
    if (isShared) Wait("Waiting for your agent", Modifier.padding(top = 16.dp))
    Fine("The line works for 10 minutes. ${if (isShared) "You can close this page: it goes on when your agent is in." else "At your computer now? Open Zirkular there, and go on with these steps."}")
}

/** Keeps a code that works while the page is looked at, and tries again when the connection is back. */
@Composable
private fun rememberLineCode(first: FirstSteps, tools: SetUpTools): LineCode {
    val code = remember { LineCode(first::keptNow, first::keep, tools.makeCode, first.replica::now) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(code, lifecycle, tools.canWrite) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { code.follow() } }
    return code
}

@Composable
private fun NoLine(code: LineCode) {
    val scope = rememberCoroutineScope()
    Fine("Zirkular could not make your line. Check your connection.")
    Do("Try again", { scope.launch { code.follow() } })
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WriteStep(s: SetUp, tools: SetUpTools) {
    var text by rememberSaveable { mutableStateOf("") }
    var isGiving by remember { mutableStateOf(false) }
    val field = remember { BringIntoViewRequester() }
    val agent = nameOf(s)
    fun add() {
        val title = text.trim()
        val project = s.project?.id
        if (title.isEmpty() || project == null || !tools.canWrite) return
        text = ""
        // Not made: they get their words back, unless they wrote others meanwhile.
        tools.writeScope.launch { if (!tools.actions.addIssue(project, title)) text = text.ifEmpty { title } }
    }
    fun give() {
        isGiving = true
        tools.writeScope.launch {
            tools.actions.giveIssues(s)
            isGiving = false
        }
    }
    Words("Write one thing at a time. Each becomes an issue in Backlog, where work waits. Nothing starts from there.", Modifier.padding(top = 6.dp, bottom = 16.dp), strong = "Backlog")
    s.written.forEach { WrittenIssue(it) }
    // The list grows over it.
    LaunchedEffect(s.written.size) { if (s.written.isNotEmpty()) field.bringIntoView() }
    StepField(text, { text = it }, label = "New issue", onSend = ::add, Modifier.padding(top = 14.dp).bringIntoViewRequester(field), placeholder = "What needs doing?", onAdd = ::add)
    ZkWriteDisabledNote(tools.writeNote, Modifier.padding(top = 12.dp))
    Fine("$agent asks you one thing before it starts any.")
    ZkButton("Give them to $agent", ::give, Modifier.fillMaxWidth().padding(top = 14.dp), enabled = s.written.isNotEmpty() && tools.canWrite, busy = isGiving)
}

@Composable
private fun WrittenIssue(issue: Issue) = Column {
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        StatusGlyph(IssueStatus.Backlog, size = 15.dp)
        ZkText(issue.title, style = Zk.type.body.copy(fontSize = 15.sp), maxLines = 3)
    }
    ZkDivider()
}

private const val TEXT = "text/plain"
private const val LINE = "Line for your agent"

/** Android does not say if anything was sent. */
private fun share(context: Context, line: String) =
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(TEXT).putExtra(Intent.EXTRA_TEXT, line), LINE))

private fun copyLine(context: Context, line: String, onToast: (String) -> Unit): Boolean {
    val ok = copyToClipboard(context, LINE, line)
    onToast(if (ok) "Line copied" else "Copy failed")
    return ok
}
