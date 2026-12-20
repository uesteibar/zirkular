package com.uesteibar.zirkular.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

private const val BOLD = "**"
private const val ITALIC = "*"
private val LIST_MAX_HEIGHT = 264.dp
private val ROW_HEIGHT = 44.dp
private val TOOL_SIZE = 44.dp

/**
 * What sits above the keyboard while [editor] has the caret: the `@` list or the `/` menu when one is being
 * typed, and always Linear's formatting row. [onPicture] opens the picker; null when pictures are not offered.
 */
@Composable
fun EditorBar(
    editor: EditorState?,
    replica: Replica,
    onPicture: (() -> Unit)?,
    modifier: Modifier = Modifier,
    visible: Boolean = editor?.isFocused == true,
) {
    if (editor == null || !visible) return
    val c = Zk.colors
    Column(modifier.fillMaxWidth().background(c.bg)) {
        Box(Modifier.fillMaxWidth().size(0.5.dp).background(c.line))
        val active = editor.trigger
        when (active?.trigger?.kind) {
            TriggerKind.Mention -> MentionList(editor, replica, active.trigger.query)
            TriggerKind.Slash -> SlashList(editor, active.trigger.query)
            null -> Unit
        }
        FormatRow(editor, onPicture)
    }
}

@Composable
private fun FormatRow(editor: EditorState, onPicture: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onPicture != null) Tool(ZkIcons.Image, "Add picture", onPicture)
        TextTool("@", "Mention") { editor.typeAt() }
        Tool(ZkIcons.List, "Bulleted list") { editor.toggle(BlockKind.Bullet) }
        Tool(ZkIcons.ListChecks, "Checklist") { editor.toggle(BlockKind.Task) }
        Tool(ZkIcons.Code, "Code block") { editor.toggle(BlockKind.Code) }
        Tool(ZkIcons.Quote, "Quote") { editor.toggle(BlockKind.Quote) }
        TextTool("B", "Bold") { editor.mark(BOLD) }
        TextTool("I", "Italic") { editor.mark(ITALIC) }
    }
}

@Composable
private fun Tool(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(TOOL_SIZE).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        ZkIcon(icon, tint = Zk.colors.t2)
    }
}

@Composable
private fun TextTool(text: String, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(TOOL_SIZE).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        ZkText(text, style = Zk.type.heading, color = Zk.colors.t2)
    }
}

@Composable
private fun MentionList(editor: EditorState, replica: Replica, query: String) {
    val all = remember(replica.members, replica.projects, replica.issues) { mentionItems(replica) }
    val items = remember(all, query) { filterMentions(all, query) }
    if (items.isEmpty()) return
    Column(Modifier.fillMaxWidth().heightIn(max = LIST_MAX_HEIGHT).verticalScroll(rememberScrollState())) {
        MentionGroup.entries.forEach { group ->
            val rows = items.filter { it.group == group }
            if (rows.isEmpty()) return@forEach
            ZkText(group.title, Modifier.padding(start = ZkDimens.page, top = 10.dp, bottom = 2.dp), style = Zk.type.secondary, color = Zk.colors.t3)
            rows.forEach { MentionRow(it, replica) { editor.mention(it.token) } }
        }
    }
}

@Composable
private fun MentionRow(item: MentionItem, replica: Replica, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = ROW_HEIGHT).clickable(role = Role.Button, onClick = onClick).padding(horizontal = ZkDimens.page),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val member = item.member
        when {
            member != null -> ZkAvatar(member.avatar, member.isAgent, size = 24.dp, image = member.avatarImage)
            item.group == MentionGroup.Projects -> ZkProjectIcon(replica.projects[item.projectId], size = 20.dp)
        }
        ZkText(item.label, Modifier.weight(1f), maxLines = 1)
        if (item.hint.isNotEmpty()) ZkText(item.hint, style = Zk.type.secondary, color = Zk.colors.t4)
    }
}

@Composable
private fun SlashList(editor: EditorState, query: String) {
    val commands = remember(query) { slashCommands(query) }
    if (commands.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        commands.forEach { command ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = ROW_HEIGHT).clickable(role = Role.Button) { editor.slash(command) }.padding(horizontal = ZkDimens.page),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ZkIcon(iconOf(command), tint = Zk.colors.t2, size = 20.dp)
                ZkText(command.label)
            }
        }
    }
}

private fun iconOf(command: SlashCommand): ImageVector = when (command) {
    SlashCommand.Heading -> ZkIcons.Heading2
    SlashCommand.Checklist -> ZkIcons.ListChecks
    SlashCommand.CodeBlock -> ZkIcons.Code
    SlashCommand.Quote -> ZkIcons.Quote
    SlashCommand.Divider -> ZkIcons.Minus
}
