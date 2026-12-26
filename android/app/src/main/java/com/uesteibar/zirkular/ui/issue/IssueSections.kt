package com.uesteibar.zirkular.ui.issue

import android.net.Uri
import com.uesteibar.zirkular.text.TextField
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.LaunchedEffect
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.IssueLink
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.RelationKind
import com.uesteibar.zirkular.replica.openBlockers
import com.uesteibar.zirkular.replica.storedLink
import com.uesteibar.zirkular.replica.MediaKind
import com.uesteibar.zirkular.replica.formatSize
import com.uesteibar.zirkular.replica.normalizePullRequest
import com.uesteibar.zirkular.replica.parentOf
import com.uesteibar.zirkular.replica.pullRequestProblem
import com.uesteibar.zirkular.replica.mediaKind
import com.uesteibar.zirkular.replica.progress
import com.uesteibar.zirkular.replica.referencedFileIds
import com.uesteibar.zirkular.replica.relationsOf
import com.uesteibar.zirkular.replica.subIssues
import com.uesteibar.zirkular.replica.visibleFiles
import com.uesteibar.zirkular.ui.components.Clamp
import com.uesteibar.zirkular.ui.components.DESCRIPTION_LINES
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.files.FileMedia
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.RichEditor
import com.uesteibar.zirkular.ui.markdown.Markdown
import com.uesteibar.zirkular.ui.pickers.ADD_RELATION
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

private const val DUPLICATED_BY = "Duplicated by"
private const val ADD_DESCRIPTION = "Add description…"
private const val ADD_SUB_ISSUES = "Add sub-issues"
private const val ADD_SUB_ISSUE_PLACEHOLDER = "Sub-issue title"
const val LINK_A_PULL_REQUEST = "Link a pull request"
private const val LINK_PLACEHOLDER = "Paste a pull request link"

private fun statusOf(wire: String) = IssueStatus.entries.firstOrNull { it.wire == wire } ?: IssueStatus.Backlog

/**
 * The description. Where the person may write it is the editor itself, with no mode to enter: a tap puts the caret
 * there and what is typed is saved as it goes. Otherwise it is read as Markdown. A field with the caret or with
 * text still to save stays an editor, also offline.
 */
@Composable
fun DescriptionSection(ctx: IssueContext, field: TextField, editor: EditorState, onPicture: (Uri) -> Unit, modifier: Modifier = Modifier) {
    val box = modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = ZkDimens.page, vertical = 4.dp)
    if (!ctx.canWrite && !editor.isFocused && field.unsaved == null) {
        val shown = field.shown
        Box(box) {
            if (shown.isBlank()) ZkText(ADD_DESCRIPTION, color = Zk.colors.t4)
            else Clamp(DESCRIPTION_LINES) { Markdown(shown, ctx.r, ctx.credentials, ctx.nav.links) }
        }
        return
    }
    // The tap area is the text, not the "Read all" link under it. A caret in the editor opens a cut description.
    Box(box) {
        Clamp(DESCRIPTION_LINES, expandOnFocus = editor.isFocused) {
            Box(Modifier.fillMaxWidth().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { editor.focusEnd() }) {
                RichEditor(editor, ctx.r, ctx.credentials, ctx.nav.links, openUrls = true, placeholder = ADD_DESCRIPTION, onPicture = onPicture)
            }
        }
    }
}

@Composable
private fun IssueLine(key: String, ctx: IssueContext, modifier: Modifier = Modifier, end: Dp = ZkDimens.page) {
    val issue = ctx.r.issues[key]
    Row(
        modifier.fillMaxWidth().heightIn(min = ZkDimens.row).clickable(role = Role.Button) { ctx.nav.issue(key) }.padding(start = ZkDimens.page, top = 6.dp, end = end, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (issue != null) StatusGlyph(statusOf(issue.status), size = 18.dp)
        ZkText(issue?.title ?: key, Modifier.weight(1f))
        ZkText(key, style = Zk.type.secondary, color = Zk.colors.t4)
    }
}

/** Sub-issues, with how many are finished, and "Add sub-issues". A sub-issue has none: one level only. */
@Composable
fun SubIssues(issue: Issue, ctx: IssueContext, adding: Boolean, pending: List<String>, onAddingChange: (Boolean) -> Unit, onAdd: (String) -> Unit) {
    if (parentOf(ctx.r, issue.key) != null) return
    val subs = subIssues(ctx.r, issue.key).filter { it in ctx.r.issues }
    if (subs.isNotEmpty() || pending.isNotEmpty()) {
        val p = progress(ctx.r, issue.key)
        ZkSectionHeader("Sub-issues", count = p?.let { null }, trailing = p?.let { { ZkText("${it.done}/${it.total}", Modifier.padding(end = 12.dp), style = Zk.type.secondary, color = Zk.colors.t3) } })
        subs.forEach { IssueLine(it, ctx) }
        pending.forEach { title ->
            Row(Modifier.fillMaxWidth().heightIn(min = ZkDimens.row).padding(horizontal = ZkDimens.page), verticalAlignment = Alignment.CenterVertically) {
                ZkText(title, color = Zk.colors.t4, maxLines = 1)
            }
        }
    }
    if (!ctx.canWrite) return
    if (adding) {
        EntryRow(ADD_SUB_ISSUE_PLACEHOLDER, onSubmit = { onAdd(it); null }, onClose = { onAddingChange(false) }, keepOpen = true)
    } else {
        Row(
            Modifier.fillMaxWidth().heightIn(min = ZkDimens.row).clickable(role = Role.Button) { onAddingChange(true) }.padding(horizontal = ZkDimens.page),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ZkIcon(ZkIcons.Plus, tint = Zk.colors.t3)
            ZkText(ADD_SUB_ISSUES, color = Zk.colors.t3)
        }
    }
}

/**
 * Blocked by, blocks, related and duplicates, under one header with a "+": each group under its quiet label, each row
 * with a way to remove it. Without relations there is nothing.
 */
@Composable
fun Relations(issue: Issue, ctx: IssueContext, onAdd: () -> Unit, onRemove: (IssueLink) -> Unit) {
    val key = issue.key
    val rel = relationsOf(ctx.r, key)
    val groups: List<Triple<String, List<String>, (String) -> IssueLink>> = listOf(
        Triple(RelationKind.BlockedBy.label, rel.blockedBy, { other: String -> RelationKind.BlockedBy.link(key, other) }),
        Triple(RelationKind.Blocks.label, rel.blocks, { other: String -> RelationKind.Blocks.link(key, other) }),
        Triple(RelationKind.Related.label, rel.related, { other: String -> storedLink(ctx.r, RelationKind.Related.link(key, other)) }),
        Triple(RelationKind.Duplicate.label, rel.duplicateOf, { other: String -> RelationKind.Duplicate.link(key, other) }),
        Triple(DUPLICATED_BY, rel.duplicatedBy, { other: String -> IssueLink(LinkKind.DUPLICATE_OF, from = other, to = key) }),
    ).map { (label, keys, link) -> Triple(label, keys.filter { it in ctx.r.issues }, link) }.filter { it.second.isNotEmpty() }
    if (groups.isEmpty()) return
    ZkSectionHeader(
        "Relations",
        trailing = if (ctx.canWrite) {
            { ZkIconButton(ZkIcons.Plus, ADD_RELATION, onAdd, look = ZkButtonLook.Plain, size = 44.dp, iconSize = 18.dp) }
        } else {
            null
        },
    )
    groups.forEach { (label, keys, link) ->
        ZkText(label, Modifier.padding(horizontal = ZkDimens.page, vertical = 2.dp), style = Zk.type.caption, color = Zk.colors.t4)
        keys.forEach { other ->
            Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IssueLine(other, ctx, Modifier.weight(1f), end = 8.dp)
                if (ctx.canWrite) {
                    ZkIconButton(ZkIcons.X, "Remove $other", { onRemove(link(other)) }, look = ZkButtonLook.Plain, size = 44.dp, iconSize = 18.dp)
                }
            }
        }
    }
}

/** The blockers that still hold the issue back, each one a way there. */
@Composable
fun BlockedLine(key: String, ctx: IssueContext) {
    val blockers = openBlockers(ctx.r, key)
    if (blockers.isEmpty()) return
    FlowRow(
        Modifier.fillMaxWidth().padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        ZkIcon(ZkIcons.Ban, tint = Zk.colors.t4, size = 14.dp)
        ZkText("Blocked by", style = Zk.type.secondary, color = Zk.colors.t3)
        blockers.forEach { blocker ->
            Box(
                Modifier.heightIn(min = 32.dp).clickable(role = Role.Button) { ctx.nav.issue(blocker) }.padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                ZkText(blocker, style = Zk.type.secondary, color = Zk.colors.t2)
            }
        }
    }
}

/** The issue's own files, apart from those its description already shows. */
@Composable
fun Attachments(issue: Issue, ctx: IssueContext, onDownload: (IssueFile) -> Unit, onRemove: (IssueFile) -> Unit) {
    val inText = referencedFileIds(issue.description)
    val files = visibleFiles(ctx.r.files, issue.key, ctx.held).filter { it.commentId == null && it.id !in inText }
    if (files.isEmpty()) return
    ZkSectionHeader("Files", count = files.size)
    files.forEach { file ->
        if (mediaKind(file) != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = ZkDimens.page, vertical = 6.dp)) {
                FileMedia(file, file.name, ctx.credentials, ctx.nav.picture)
            }
        } else {
            Row(
                Modifier.fillMaxWidth().heightIn(min = ZkDimens.row).clickable(role = Role.Button) { onDownload(file) }.padding(start = ZkDimens.page, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ZkIcon(ZkIcons.FileText, tint = Zk.colors.t2)
                Column(Modifier.weight(1f)) {
                    ZkText(file.name)
                    ZkText(formatSize(file.size), style = Zk.type.secondary, color = Zk.colors.t3)
                }
                ZkIconButton(ZkIcons.X, "Remove ${file.name}", { onRemove(file) }, look = ZkButtonLook.Plain, size = 44.dp, iconSize = 18.dp, enabled = ctx.canWrite)
            }
        }
    }
}

/**
 * Linked pull requests, each opening in the browser, with a way to unlink and a "+" to link another. With none linked
 * the section is one quiet "Link a pull request" row that opens the paste row.
 */
@Composable
fun PullRequests(
    issue: Issue,
    ctx: IssueContext,
    linking: Boolean,
    onLinkingChange: (Boolean) -> Unit,
    onLink: (String) -> Unit,
    onUnlink: (String) -> Unit,
) {
    if (issue.pullRequests.isEmpty() && !linking) {
        if (ctx.canWrite) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = ZkDimens.row).clickable(role = Role.Button) { onLinkingChange(true) }.padding(horizontal = ZkDimens.page),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ZkIcon(ZkIcons.Link, tint = Zk.colors.t3)
                ZkText(LINK_A_PULL_REQUEST, color = Zk.colors.t3)
            }
        }
        return
    }
    ZkSectionHeader(
        "Pull requests",
        count = issue.pullRequests.size.takeIf { it > 0 },
        trailing = if (issue.pullRequests.isNotEmpty() && !linking && ctx.canWrite) {
            { ZkIconButton(ZkIcons.Plus, LINK_A_PULL_REQUEST, { onLinkingChange(true) }, look = ZkButtonLook.Plain, size = 44.dp, iconSize = 18.dp) }
        } else {
            null
        },
    )
    issue.pullRequests.forEach { url ->
        val pr = describePullRequest(url)
        Row(
            Modifier.fillMaxWidth().heightIn(min = ZkDimens.row).clickable(role = Role.Button) { ctx.nav.url(url) }.padding(start = ZkDimens.page, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ZkIcon(ZkIcons.Link, tint = Zk.colors.t2)
            ZkText(pr.label, Modifier.weight(1f))
            ZkIconButton(ZkIcons.X, "Unlink ${pr.label}", { onUnlink(url) }, look = ZkButtonLook.Plain, size = 44.dp, iconSize = 18.dp, enabled = ctx.canWrite)
        }
    }
    if (linking && ctx.canWrite) {
        EntryRow(
            LINK_PLACEHOLDER,
            onSubmit = { raw -> pullRequestProblem(issue.pullRequests, raw) ?: run { onLink(normalizePullRequest(raw)!!); null } },
            onClose = { onLinkingChange(false) },
            pasteSubmits = { normalizePullRequest(it) != null },
            keyboardType = KeyboardType.Uri,
        )
    }
}
