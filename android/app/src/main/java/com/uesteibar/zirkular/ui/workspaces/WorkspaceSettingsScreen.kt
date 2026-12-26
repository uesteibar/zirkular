package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.WorkspaceRole
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.activeMembers
import com.uesteibar.zirkular.ui.components.scrollToSection
import com.uesteibar.zirkular.ui.components.ZkActionSheet
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkPageTitle
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkReplicaOfflineState
import com.uesteibar.zirkular.ui.components.ZkRow
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.members.PictureSheet
import com.uesteibar.zirkular.ui.members.PillActionButton
import com.uesteibar.zirkular.ui.members.ZoneBlock
import com.uesteibar.zirkular.ui.shell.pillContentPadding
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

const val WORKSPACE_SETTINGS_ROUTE = "workspace/settings"

/** The Members header: after the title and General. */
private const val MEMBERS_ITEM = 2

private const val DISABLED_ALPHA = 0.4f
private const val AGENT = "Agent"
private const val ONLY_OWNER = "The only owner"

/** The name and address of the open workspace, who is in it, and its end. An owner changes them; a member reads them. */
@Composable
fun WorkspaceSettingsScreen(
    workspace: Workspace,
    workspaces: List<Workspace>,
    host: String,
    meId: String,
    replica: ReplicaStore,
    actions: WorkspaceActions,
    writeScope: CoroutineScope,
    onRemove: (Member) -> Unit,
    onToast: (String) -> Unit,
    onBack: () -> Unit,
    /** Whether to bring Members and their roles into view. */
    showMembers: Boolean = false,
    onMembersShown: () -> Unit = {},
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val writeRefused = state.writeRefusedReason
    val canChange = workspace.isOwned && writeRefused == null
    var editing by rememberSaveable { mutableStateOf(false) }
    var addressFirst by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<Member?>(null) }
    var picturing by remember { mutableStateOf(false) }
    var savingPicture by remember { mutableStateOf(false) }
    // The chip keeps the grey of its place in the member's list, as in the menu.
    val at = workspaces.indexOfFirst { it.id == workspace.id }
    val humans = activeMembers(state.view, Member.KIND_HUMAN)
    val members = humans + activeMembers(state.view, Member.KIND_AGENT)

    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        ZkTopBar(onBack = onBack)
        if (!state.ready) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (state.connection == ConnectionState.Offline) {
                    ZkReplicaOfflineState(state = state, onRetry = { scope.launch { replica.catchUp() } })
                } else {
                    ZkSpinner()
                }
            }
            return@Column
        }
        val listState = rememberLazyListState()
        val membersScroll = scrollToSection(listState, MEMBERS_ITEM.takeIf { showMembers }, onMembersShown)
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().then(membersScroll),
            state = listState,
            contentPadding = pillContentPadding(top = 4.dp, extraBottom = 12.dp),
        ) {
            item(key = "title") { ZkPageTitle("Workspace settings") }
            item(key = "general") {
                ZkSectionHeader("General")
                fun edit(address: Boolean): (() -> Unit)? = {
                    addressFirst = address
                    editing = true
                }.takeIf { canChange }
                ZkRow(
                    "Picture",
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            WorkspaceChip(workspace, at, Modifier.alpha(if (savingPicture) DISABLED_ALPHA else 1f), size = 28.dp)
                            if (canChange) ZkIcon(ZkIcons.ChevronRight, tint = Zk.colors.t4, size = 16.dp)
                        }
                    },
                    onClick = { picturing = true }.takeIf { canChange && !savingPicture },
                )
                ZkRow("Name", trailing = { Setting(workspace.name, canChange) }, onClick = edit(address = false))
                ZkRow("Address", trailing = { Setting("$host/${workspace.slug}", canChange) }, onClick = edit(address = true))
                if (workspace.isOwned) {
                    ZkWriteDisabledNote(state.pageWriteNote, Modifier.padding(horizontal = ZkDimens.page, vertical = 8.dp))
                } else {
                    ZkText(
                        "Only an owner can change them.",
                        Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp),
                        style = Zk.type.secondary,
                        color = Zk.colors.t3,
                    )
                }
                Spacer(Modifier.height(8.dp))
                ZkDivider()
            }
            item(key = "members") { ZkSectionHeader("Members", count = members.size) }
            items(members, key = { it.id }) { member ->
                ZkRow(
                    title = member.name,
                    subtitle = member.email,
                    leading = { Box(Modifier.padding(end = 12.dp)) { ZkAvatar(member, size = 34.dp) } },
                    trailing = { Setting(roleOf(workspace, member), canChange) },
                    onClick = { picking = member }.takeIf { canChange },
                )
            }
            if (workspace.isOwned) {
                item(key = "end") {
                    ZoneBlock("Delete ${workspace.name}", "Only once its shared projects are transferred or deleted.") {
                        PillActionButton("Delete…", onClick = { deleting = true }, icon = ZkIcons.Trash2, enabled = canChange)
                    }
                }
            }
        }
    }

    fun save(picture: String?) {
        savingPicture = true
        writeScope.launch {
            actions.setPicture(workspace, picture)
            savingPicture = false
        }
    }
    PictureSheet(
        visible = picturing,
        title = "Workspace picture",
        line = if (workspace.avatarImage != null) {
            "Everyone in the workspace sees this picture."
        } else {
            "Without a picture, it shows its first letter."
        },
        hasPicture = workspace.avatarImage != null,
        busy = savingPicture,
        writeRefusedReason = writeRefused,
        onDismiss = { picturing = false },
        onImageEncoded = { save(it) },
        onRemove = { save(null) },
    ) {
        WorkspaceChip(workspace, at, size = 76.dp)
    }
    RoleSheet(
        member = picking,
        meId = meId,
        workspace = workspace,
        onPick = { member, role ->
            picking = null
            writeScope.launch { actions.setRole(workspace, member, role)?.let(onToast) }
        },
        onRemove = {
            picking = null
            onRemove(it)
        },
        onDismiss = { picking = null },
    )
    WorkspaceFormSheet(
        visible = editing,
        editing = workspace,
        host = host,
        writeRefusedReason = writeRefused,
        scope = writeScope,
        onSubmit = { name, slug -> actions.save(workspace, name, slug) },
        onDismiss = { editing = false },
        addressFirst = addressFirst,
    )
    AskFirst(
        about = workspace.takeIf { deleting },
        title = { "Delete ${it.name}?" },
        message = {
            val lost = when (val others = members.size - 1) {
                0 -> "You lose it at once"
                1 -> "You and 1 other member lose it at once"
                else -> "You and $others others lose it at once"
            }
            "$lost, with the personal projects in it. You can undo it for ten minutes."
        },
        confirmLabel = { "Delete" },
        scope = writeScope,
        act = actions::delete,
        onDone = { deleting = false },
        onDismiss = { deleting = false },
    )
}

private fun roleOf(workspace: Workspace, member: Member): String =
    if (member.isAgent) AGENT else roleLabel(workspace.roleOf(member.id))

/** What a setting holds now; one that opens has a chevron. */
@Composable
private fun Setting(value: String, opens: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        ZkText(value, style = Zk.type.secondary, color = Zk.colors.t3)
        if (opens) ZkIcon(ZkIcons.ChevronRight, tint = Zk.colors.t4, size = 16.dp)
    }
}

/** What an owner can make of a member. The server keeps at least one owner, so the last one cannot step down. */
@Composable
private fun RoleSheet(
    member: Member?,
    meId: String,
    workspace: Workspace,
    onPick: (Member, String) -> Unit,
    onRemove: (Member) -> Unit,
    onDismiss: () -> Unit,
) {
    // What the sheet says while it goes away.
    var shown by remember { mutableStateOf(member) }
    if (member != null) shown = member
    val on = shown ?: return
    val role = workspace.roleOf(on.id)
    val last = !on.isAgent && role == WorkspaceRole.OWNER && workspace.owners.size == 1
    ZkActionSheet(member != null, onDismiss, title = on.name) {
        if (!on.isAgent) {
            for (choice in listOf(WorkspaceRole.OWNER, WorkspaceRole.MEMBER)) {
                Choice(
                    label = roleLabel(choice),
                    checked = choice == role,
                    refused = ONLY_OWNER.takeIf { last && choice == WorkspaceRole.MEMBER },
                    onClick = { if (choice == role) onDismiss() else onPick(on, choice) },
                )
            }
            ZkPopoverDivider()
        }
        Choice(
            label = if (on.id == meId) "Leave workspace…" else "Remove from workspace…",
            checked = false,
            refused = ONLY_OWNER.takeIf { last },
            onClick = { onRemove(on) },
        )
    }
}

/** One choice of the sheet; [refused] says why it cannot be picked. */
@Composable
private fun Choice(label: String, checked: Boolean, refused: String?, onClick: () -> Unit) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .height(ZkDimens.pickerRow)
            .clickable(enabled = refused == null, role = Role.Button, onClick = onClick)
            .semantics { selected = checked }
            .alpha(if (refused == null) 1f else DISABLED_ALPHA)
            .padding(horizontal = ZkDimens.page),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZkText(label, Modifier.weight(1f))
        if (refused != null) ZkText(refused, style = Zk.type.secondary, color = c.t3)
        if (checked) ZkIcon(ZkIcons.Check, tint = c.t1, size = 18.dp)
    }
}
