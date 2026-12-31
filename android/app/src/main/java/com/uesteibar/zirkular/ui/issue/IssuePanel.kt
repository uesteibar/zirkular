package com.uesteibar.zirkular.ui.issue

import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.COMPLEXITY_LABEL
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.dueLabel
import com.uesteibar.zirkular.replica.dueOf
import com.uesteibar.zirkular.replica.pauseOffered
import com.uesteibar.zirkular.replica.parentOf
import com.uesteibar.zirkular.replica.waitingOn
import com.uesteibar.zirkular.ui.components.ZkChip
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.undoPastKeyboard
import com.uesteibar.zirkular.ui.daily.rememberNow
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.lists.ActivityGlyph
import com.uesteibar.zirkular.ui.lists.activityLabel
import com.uesteibar.zirkular.ui.lists.activityOf
import com.uesteibar.zirkular.ui.pickers.Property
import com.uesteibar.zirkular.ui.repeat.RepeatTarget
import com.uesteibar.zirkular.ui.repeat.repeatOf
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

private const val MAX_LABELS_SHOWN = 2
private const val REPEAT_LABEL = "Repeat"
private const val RECURRENCE_DELETED = "Its recurring issue was deleted"

/**
 * The key over the title, as in Linear: grey, then big and bold. With an editor the title is edited in place;
 * without one [title] is read. [below] is what hangs under the title.
 */
@Composable
fun IssueTitle(
    issue: Issue,
    editor: TitleEditor? = null,
    onNext: () -> Unit = {},
    modifier: Modifier = Modifier,
    title: String = issue.title,
    above: @Composable () -> Unit = {},
    below: @Composable () -> Unit = {},
) {
    Column(modifier.fillMaxWidth().padding(horizontal = ZkDimens.page).padding(top = 4.dp, bottom = 12.dp)) {
        above()
        ZkText(issue.key, style = Zk.type.heading.copy(fontWeight = FontWeight.Normal), color = Zk.colors.t3)
        Spacer(Modifier.padding(top = 2.dp))
        if (editor == null) {
            ZkText(title, style = Zk.type.title, maxLines = 6)
        } else {
            EditableTitle(editor, onNext)
        }
        below()
    }
}

/** A title edited in place, one line that wraps: Enter moves on with [onNext] instead of breaking the line. */
@Composable
fun EditableTitle(editor: TitleEditor, onNext: () -> Unit, modifier: Modifier = Modifier) {
    val c = Zk.colors
    var typed by remember(editor) { mutableStateOf(TextFieldValue(editor.text)) }
    // Text that came from the server takes the caret to its end, as on the web.
    val value = if (typed.text == editor.text) typed else TextFieldValue(editor.text, TextRange(editor.text.length))
    BasicTextField(
        value = value,
        onValueChange = {
            typed = it.copy(text = normalizeTitleInput(it.text))
            // Also called when only the caret moved, which is not typing.
            if (it.text != value.text) editor.type(it.text)
        },
        modifier = modifier
            .fillMaxWidth()
            .undoPastKeyboard()
            .onFocusChanged { editor.focusChanged(it.isFocused) }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.keyCode != android.view.KeyEvent.KEYCODE_ENTER && native.keyCode != android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    return@onPreviewKeyEvent false
                }
                if (native.action == android.view.KeyEvent.ACTION_DOWN && native.repeatCount == 0) onNext()
                true
            },
        textStyle = Zk.type.title.copy(color = c.t1),
        cursorBrush = SolidColor(c.t1),
        singleLine = false,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Sentences,
            imeAction = ImeAction.Next,
        ),
        keyboardActions = KeyboardActions(onNext = { onNext() }),
    )
}

/** The property chips in one quiet tray, a chip for each property whether it has a value or not. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PropertyPanel(
    issue: Issue,
    ctx: IssueContext,
    actions: IssueActions,
    onOpen: (Property) -> Unit,
    modifier: Modifier = Modifier,
    onRepeat: (RepeatTarget) -> Unit = {},
) {
    val r = ctx.r
    val c = Zk.colors
    val assignee = issue.assigneeId?.let { r.members[it] }
    val epic = issue.epicId?.let { r.epics[it] }
    val parent = parentOf(r, issue.key)
    val now = rememberNow()
    val due = dueOf(issue, now.zone)
    Box(modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.wash).padding(8.dp)) {
      Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val status = IssueStatus.entries.firstOrNull { it.wire == issue.status } ?: IssueStatus.Backlog
            ZkChip({ onOpen(Property.Status) }, label = STATUS_LABEL[issue.status] ?: issue.status, leading = { StatusGlyph(status, size = 16.dp) })
            ZkChip(
                { onOpen(Property.Assignee) },
                label = assignee?.short ?: "Assignee",
                placeholder = assignee == null,
                icon = if (assignee == null) ZkIcons.UserRound else null,
                leading = assignee?.let { { ZkAvatar(it, size = 18.dp) } },
            )
            ZkChip({ onOpen(Property.Epic) }, label = epic?.name ?: "Epic", placeholder = epic == null, icon = ZkIcons.Layers)
            ZkChip({ onOpen(Property.Labels) }, label = labelsText(issue.labels), placeholder = issue.labels.isEmpty(), icon = ZkIcons.Tag)
            ZkChip(
                { onOpen(Property.Due) },
                label = due?.let { "Due ${dueLabel(it, now.toLocalDate())}" } ?: "Due date",
                placeholder = due == null,
                icon = ZkIcons.Calendar,
            )
            val repeat = repeatOf(issue, r.recurrences)
            val rec = (repeat as? RepeatTarget.OfRecurrence)?.let { r.recurrences[it.id] }
            ZkChip(
                { repeat?.let(onRepeat) },
                label = rec?.sentence ?: REPEAT_LABEL,
                placeholder = rec == null,
                modifier = if (repeat == null) Modifier.semantics { stateDescription = RECURRENCE_DELETED } else Modifier,
                icon = ZkIcons.Repeat,
                enabled = repeat != null,
            )
            ZkChip(
                { onOpen(Property.Complexity) },
                label = issue.complexity?.let { COMPLEXITY_LABEL[it] ?: it } ?: "Complexity",
                placeholder = issue.complexity == null,
                icon = ZkIcons.Gauge,
            )
            ZkChip({ onOpen(Property.Parent) }, label = parent ?: "Parent", placeholder = parent == null, icon = ZkIcons.CornerDownRight)
        }
        ActivityRow(issue, ctx)
        ClaimRow(issue, ctx, actions)
        PausedRow(issue, ctx, actions)
      }
    }
}

private fun labelsText(labels: List<String>): String = when {
    labels.isEmpty() -> "Labels"
    labels.size <= MAX_LABELS_SHOWN -> labels.joinToString(", ")
    else -> "${labels.take(MAX_LABELS_SHOWN).joinToString(", ")} +${labels.size - MAX_LABELS_SHOWN}"
}

/** A quiet line of text with one or two plain actions on its right. */
@Composable
private fun QuietLine(
    text: String,
    modifier: Modifier = Modifier,
    muted: Boolean = false,
    tag: String? = null,
    actions: List<Pair<String, () -> Unit>> = emptyList(),
) {
    val c = Zk.colors
    Row(
        modifier.fillMaxWidth().padding(start = ZkDimens.page, end = 8.dp, top = 8.dp).heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkText(text, Modifier.weight(1f), style = Zk.type.secondary, color = if (muted) c.t4 else c.t2, maxLines = 3)
        if (tag != null) {
            Spacer(Modifier.width(8.dp))
            ZkText(tag, style = Zk.type.caption, color = c.t3)
        }
        actions.forEach { (label, onClick) ->
            Box(
                Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) { ZkText(label, style = Zk.type.label, color = c.t1) }
        }
    }
}

/** What the agent does now, for how long, and why it waits. The claim below only says whose the work is. */
@Composable
private fun ActivityRow(issue: Issue, ctx: IssueContext) {
    val activity = activityOf(issue, ctx.now) ?: return
    val says = if (activity.working) "${ctx.name(activity.member)} is working now" else activityLabel(activity)
    PanelLine(
        listOfNotNull(says, activity.reason).joinToString(" · "),
        fixed = rel(activity.since, ctx.now),
        color = Zk.colors.t1,
        labelLines = Int.MAX_VALUE, // the reason in full
        leading = { Box(Modifier.width(16.dp), contentAlignment = Alignment.Center) { ActivityGlyph(activity, 14.dp, Zk.colors.t1) } },
    )
}

/**
 * Who holds the issue, on one line of the chip panel. The label gives way with an ellipsis before "renewed …" wraps, and
 * Release stays on the right of the same line. Only when "renewed …" would cut the holder's name, as with large text,
 * does it move to a line of its own.
 */
@Composable
private fun ClaimRow(issue: Issue, ctx: IssueContext, actions: IssueActions) {
    val claim = issue.claim ?: return
    val stale = isStale(claim, ctx.now)
    val holder = ctx.r.members[claim.member]
    val claimedBy = "Claimed by ${holder?.short ?: "someone"}"
    PanelLine(
        listOfNotNull(claimedBy, claim.label?.takeIf { it.isNotEmpty() }).joinToString(" · "),
        keep = claimedBy,
        fixed = "renewed ${relLong(claim.renewedAt, ctx.now)}",
        color = if (stale) Zk.colors.t4 else Zk.colors.t2,
        tag = if (stale) "Stale" else null,
        leading = holder?.let { m -> { ZkAvatar(m, modifier = if (stale) Modifier.alpha(0.55f) else Modifier, size = 16.dp) } },
        action = if (ctx.iAmHuman && ctx.canWrite) "Release" to { actions.release(issue.key) } else null,
    )
}

@Composable
private fun PausedRow(issue: Issue, ctx: IssueContext, actions: IssueActions) {
    if (issue.pausedBy.isNullOrEmpty()) return
    val by = if (issue.pausedBy == ctx.me) "you" else ctx.name(issue.pausedBy)
    PanelLine(
        "Paused by $by",
        fixed = issue.pausedAt?.let { relLong(it, ctx.now) },
        action = if (ctx.canWrite) "Resume" to { actions.resume(issue.key) } else null,
    )
}

@Composable
private fun PanelLine(
    label: String,
    fixed: String?,
    keep: String = label,
    color: Color = Zk.colors.t2,
    labelLines: Int = 2,
    tag: String? = null,
    leading: (@Composable () -> Unit)? = null,
    action: Pair<String, () -> Unit>? = null,
) {
    val c = Zk.colors
    Row(Modifier.fillMaxWidth().padding(start = 8.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(6.dp))
            }
            BoxWithConstraints(Modifier.weight(1f)) {
                val measurer = rememberTextMeasurer()
                val secondary = Zk.type.secondary
                val caption = Zk.type.caption
                fun width(text: String, style: TextStyle) = measurer.measure(text, style, softWrap = false, maxLines = 1).size.width
                val rest = (fixed?.let { width(" · $it", secondary) } ?: 0) +
                    (tag?.let { with(LocalDensity.current) { 8.dp.roundToPx() } + width(it, caption) } ?: 0)
                // The time and the tag share the line until they would cut what the line must keep, as large text does.
                val below = width(keep, secondary) + rest > constraints.maxWidth
                val after: @Composable (String) -> Unit = { separator ->
                    if (fixed != null) ZkText("$separator$fixed", style = secondary, color = color, maxLines = 1)
                    if (tag != null) {
                        Spacer(Modifier.width(8.dp))
                        ZkText(tag, style = caption, color = c.t3, maxLines = 1)
                    }
                }
                if (below) {
                    Column {
                        ZkText(label, style = secondary, color = color, maxLines = labelLines)
                        Row(verticalAlignment = Alignment.CenterVertically) { after("") }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ZkText(label, Modifier.weight(1f, fill = false), style = secondary, color = color, maxLines = 1)
                        after(" · ")
                    }
                }
            }
        }
        action?.let { (text, onClick) ->
            Box(
                Modifier.heightIn(min = 40.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) { ZkText(text, style = Zk.type.label, color = c.t1, maxLines = 1) }
        }
    }
}

/** The banner on a waiting issue: who it waits on, and a way into the request when it is for you. */
@Composable
fun WaitingBanner(issue: Issue, ctx: IssueContext, modifier: Modifier = Modifier) {
    val waiting = waitingOn(ctx.r, issue.key, ctx.me) ?: return
    val request = ctx.r.requests.values
        .filter { it.issueKey == issue.key && it.state == com.uesteibar.zirkular.replica.AgentRequest.PENDING && (!waiting.mine || it.to == ctx.me) }
        .minByOrNull { it.createdAt }
    QuietLine(
        if (waiting.mine) "Waiting on you" else "Waiting on ${ctx.name(waiting.who)}",
        modifier,
        actions = if (waiting.mine && request != null) listOf("Answer" to { ctx.nav.request(request.id) }) else emptyList(),
    )
}
