package com.uesteibar.zirkular.ui.members

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Device
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.components.ZkReplicaOfflineState
import com.uesteibar.zirkular.ui.components.ZkRow
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.shell.PillClearance
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.zkFloating
import kotlinx.coroutines.launch

/**
 * Member detail page (`member/{id}`) and Profile (`profile` when [memberId] == [meId]).
 * Matches approved ZIR-88 design (`03-agent-page-light.png`, `04-profile-connect-phone-dark.png`)
 * and `web/src/views/Members.tsx`, `AvatarPicker.tsx`, `Devices.tsx`, `PhoneSheet.tsx`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MemberScreen(
    memberId: String,
    meId: String,
    pushed: Boolean,
    credentials: Credentials,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    api: ZirkularApi,
    onBack: () -> Unit,
    onOpenIssue: (String) -> Unit,
    onOpenRequest: (String) -> Unit,
    onRevoked: (Member) -> Unit,
    onProfileUpdated: () -> Unit,
    onSignOut: () -> Unit,
    onToast: (String, (() -> Unit)?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by replica.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val now = rememberClockMillis(60_000L)

    val isMe = memberId == meId
    val member = state.view.members[memberId]
    val writeRefused = state.writeRefusedReason

    var moreOpen by remember { mutableStateOf(false) }
    var avatarSheetOpen by rememberSaveable { mutableStateOf(false) }
    var avatarBusy by remember { mutableStateOf(false) }
    var connectPhoneOpen by rememberSaveable { mutableStateOf(false) }
    var signOutConfirmOpen by rememberSaveable { mutableStateOf(false) }
    var revokeAgentConfirm by remember(memberId) { mutableStateOf(false) }
    var revokeAgentBusy by remember(memberId) { mutableStateOf(false) }

    // Devices state (only loaded on own profile; not held in the replica).
    var devices by remember(memberId) { mutableStateOf<List<Device>?>(null) }
    var devicesProblem by remember(memberId) { mutableStateOf<String?>(null) }
    var confirmingDeviceId by remember(memberId) { mutableStateOf<String?>(null) }
    var revokingDeviceId by remember(memberId) { mutableStateOf<String?>(null) }

    suspend fun loadDevices(quiet: Boolean = false) {
        if (!isMe) return
        runCatching { api.devices(credentials) }
            .onSuccess {
                devices = it
                devicesProblem = null
            }
            .onFailure { e ->
                if (!quiet) devicesProblem = e.message ?: "Could not load your devices"
            }
    }

    LaunchedEffect(isMe, state.connection) {
        if (isMe && state.connection == ConnectionState.Live) {
            loadDevices(quiet = devices != null)
        }
    }

    val isAgent = member?.isAgent == true
    val isRevoked = (member?.revokedAt ?: 0L) != 0L
    val showOverflow = member != null && (isMe || (isAgent && !isRevoked))

    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        Box(Modifier.fillMaxWidth()) {
            ZkTopBar(
                title = if (pushed) null else "Profile",
                onBack = if (pushed) onBack else null,
                actions = if (showOverflow) {
                    listOf(ZkAction(ZkIcons.Ellipsis, "More") { moreOpen = true })
                } else {
                    emptyList()
                },
            )
            if (showOverflow) {
                val target = member
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = ZkDimens.page),
                ) {
                    ZkPopoverMenu(expanded = moreOpen, onDismiss = { moreOpen = false }) {
                        if (isMe) {
                            ZkPopoverItem(
                                label = "Change picture",
                                icon = ZkIcons.Camera,
                                onClick = {
                                    moreOpen = false
                                    avatarSheetOpen = true
                                },
                            )
                            ZkPopoverDivider()
                            ZkPopoverItem(
                                label = "Sign out",
                                icon = ZkIcons.LogOut,
                                onClick = {
                                    moreOpen = false
                                    signOutConfirmOpen = true
                                },
                            )
                        } else if (target != null) {
                            ZkPopoverItem(
                                label = "Copy ID",
                                icon = ZkIcons.Copy,
                                onClick = {
                                    moreOpen = false
                                    val ok = copyToClipboard(context, "Member ID", target.id)
                                    onToast(if (ok) "${target.id} copied" else "Copy failed", null)
                                },
                            )
                            ZkPopoverDivider()
                            ZkPopoverItem(
                                label = "Revoke token",
                                icon = ZkIcons.KeyRound,
                                strong = true,
                                onClick = {
                                    moreOpen = false
                                    revokeAgentConfirm = true
                                    scope.launch {
                                        val lastIdx = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                                        listState.animateScrollToItem(lastIdx)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        when {
            !state.ready && state.connection == ConnectionState.Offline -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ZkReplicaOfflineState(state = state, onRetry = { scope.launch { replica.catchUp() } })
                }
            }
            !state.ready -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ZkSpinner()
                }
            }
            member == null -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ZkEmptyState(ZkIcons.UserRoundX, "Not found")
                }
            }
            else -> {
                val view = state.view
                val claims = claimsByMember(view, member.id, now)
                val waiting = if (!isRevoked) waitingRequestsForMember(view, member) else emptyList()
                val assigned = assignedIssuesOf(view, member.id)

                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    // Hero
                    item(key = "hero") {
                        MemberHero(
                            member = member,
                            isMe = isMe,
                            avatarBusy = avatarBusy,
                            now = now,
                            onAvatarClick = { if (isMe) avatarSheetOpen = true },
                        )
                    }

                    // Handling (claims)
                    if (claims.isNotEmpty()) {
                        item(key = "sec-handling") {
                            Spacer(Modifier.height(10.dp))
                            ZkSectionHeader("Handling", count = claims.size)
                        }
                        items(claims, key = { "claim-${it.key}" }) { issue ->
                            ClaimIssueRow(issue = issue, now = now, onClick = { onOpenIssue(issue.key) })
                        }
                        item(key = "div-handling") {
                            Spacer(Modifier.height(8.dp))
                            ZkDivider()
                        }
                    }

                    // Waiting requests
                    if (waiting.isNotEmpty()) {
                        item(key = "sec-waiting") {
                            ZkSectionHeader(
                                title = if (isAgent) "Waiting for a human" else "Waiting for ${member.short}",
                                count = waiting.size,
                            )
                        }
                        items(waiting, key = { "req-${it.id}" }) { req ->
                            WaitingRequestRow(
                                request = req,
                                now = now,
                                onClick = {
                                    if (req.to == meId) onOpenRequest(req.id) else onOpenIssue(req.issueKey)
                                },
                            )
                        }
                        item(key = "div-waiting") {
                            Spacer(Modifier.height(8.dp))
                            ZkDivider()
                        }
                    }

                    // Assigned issues
                    item(key = "sec-assigned") {
                        if (claims.isEmpty() && waiting.isEmpty()) Spacer(Modifier.height(10.dp))
                        ZkSectionHeader("Assigned", count = assigned.size)
                    }
                    if (assigned.isEmpty()) {
                        item(key = "empty-assigned") {
                            ZkText(
                                text = "No issues assigned.",
                                modifier = Modifier.padding(horizontal = ZkDimens.page, vertical = 14.dp),
                                style = Zk.type.body,
                                color = Zk.colors.t3,
                            )
                        }
                    } else {
                        items(assigned, key = { "issue-${it.key}" }) { issue ->
                            AssignedIssueRow(issue = issue, onClick = { onOpenIssue(issue.key) })
                        }
                    }

                    // Self: Devices + Account sign out
                    if (isMe) {
                        item(key = "div-devices") {
                            Spacer(Modifier.height(8.dp))
                            ZkDivider()
                        }
                        item(key = "sec-devices") {
                            ZkSectionHeader(
                                title = "Devices",
                                count = devices?.size,
                                trailing = {
                                    PillActionButton(
                                        label = "Connect another phone",
                                        icon = ZkIcons.Smartphone,
                                        small = true,
                                        enabled = writeRefused == null,
                                        onClick = { connectPhoneOpen = true },
                                    )
                                },
                            )
                        }
                        if (writeRefused != null) {
                            item(key = "devices-offline") {
                                ZkWriteDisabledNote(
                                    reason = writeRefused,
                                    modifier = Modifier.padding(horizontal = ZkDimens.page, vertical = 8.dp),
                                )
                            }
                        }
                        val problem = devicesProblem
                        val list = devices
                        when {
                            problem != null -> {
                                item(key = "devices-problem") {
                                    ZkText(
                                        text = problem,
                                        modifier = Modifier.padding(horizontal = ZkDimens.page, vertical = 12.dp),
                                        style = Zk.type.secondary,
                                        color = Zk.colors.t3,
                                        maxLines = 3,
                                    )
                                }
                            }
                            list == null -> {
                                item(key = "devices-loading") {
                                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                                        ZkSpinner(size = 18.dp)
                                    }
                                }
                            }
                            list.isEmpty() -> {
                                item(key = "devices-empty") {
                                    ZkText(
                                        text = "No phones signed in yet.",
                                        modifier = Modifier.padding(horizontal = ZkDimens.page, vertical = 12.dp),
                                        style = Zk.type.secondary,
                                        color = Zk.colors.t3,
                                    )
                                }
                            }
                            else -> {
                                items(list, key = { "dev-${it.id}" }) { device ->
                                    DeviceRow(
                                        device = device,
                                        now = now,
                                        confirming = confirmingDeviceId == device.id,
                                        busy = revokingDeviceId == device.id,
                                        enabled = writeRefused == null && revokingDeviceId == null,
                                        onConfirmingChange = { open ->
                                            confirmingDeviceId = if (open) device.id else null
                                        },
                                        onRevoke = {
                                            if (device.current) {
                                                confirmingDeviceId = null
                                                onSignOut()
                                            } else {
                                                revokingDeviceId = device.id
                                                scope.launch {
                                                    runCatching { api.revokeDevice(credentials, device.id) }
                                                        .onSuccess {
                                                            confirmingDeviceId = null
                                                            onToast("${device.name} is signed out", null)
                                                            loadDevices(quiet = true)
                                                        }
                                                        .onFailure { e ->
                                                            onToast(e.message ?: "Could not revoke", null)
                                                        }
                                                    revokingDeviceId = null
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        // Account sign-out zone
                        item(key = "account-zone") {
                            ZoneBlock(
                                title = "Account",
                                description = "Signs you out on this phone. To sign in again, pair it from the web.",
                            ) {
                                PillActionButton(
                                    label = "Sign out",
                                    icon = ZkIcons.LogOut,
                                    onClick = { signOutConfirmOpen = true },
                                )
                            }
                        }
                    }

                    // Agent: Token revocation zone
                    if (isAgent && !isRevoked) {
                        item(key = "token-zone") {
                            ZoneBlock(
                                title = "Token",
                                description = "Revoking signs ${member.short} out. Its issues and history stay.",
                            ) {
                                if (writeRefused != null) {
                                    ZkWriteDisabledNote(writeRefused, Modifier.padding(bottom = 10.dp))
                                }
                                InlineRevokeConfirm(
                                    triggerLabel = "Revoke token",
                                    triggerIcon = ZkIcons.KeyRound,
                                    confirming = revokeAgentConfirm,
                                    onConfirmingChange = { revokeAgentConfirm = it },
                                    enabled = writeRefused == null && !revokeAgentBusy,
                                    busy = revokeAgentBusy,
                                    onConfirm = {
                                        revokeAgentBusy = true
                                        scope.launch {
                                            when (val res = writes.revokeMember(member.id)) {
                                                is WriteResult.Ok -> {
                                                    revokeAgentBusy = false
                                                    onRevoked(member)
                                                }
                                                is WriteResult.Refused -> {
                                                    revokeAgentBusy = false
                                                    revokeAgentConfirm = false
                                                    onToast(res.message, null)
                                                }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }

                    item(key = "clearance") {
                        PillClearance()
                    }
                }
            }
        }
    }

    if (isMe && member != null) {
        AvatarSheet(
            visible = avatarSheetOpen,
            member = member,
            busy = avatarBusy,
            writeRefusedReason = writeRefused,
            onDismiss = { avatarSheetOpen = false },
            onImageEncoded = { dataUri ->
                avatarBusy = true
                scope.launch {
                    when (val res = writes.setMemberAvatar(member.id, dataUri)) {
                        is WriteResult.Ok -> {
                            onProfileUpdated()
                            onToast("Picture updated", null)
                        }
                        is WriteResult.Refused -> onToast(res.message, null)
                    }
                    avatarBusy = false
                }
            },
            onRemove = {
                val previous = member.avatarImage
                avatarBusy = true
                scope.launch {
                    when (val res = writes.setMemberAvatar(member.id, null)) {
                        is WriteResult.Ok -> {
                            onProfileUpdated()
                            if (!previous.isNullOrBlank()) {
                                onToast("Picture removed") {
                                    scope.launch {
                                        when (val undoRes = writes.setMemberAvatar(member.id, previous)) {
                                            is WriteResult.Ok -> onProfileUpdated()
                                            is WriteResult.Refused -> onToast(undoRes.message, null)
                                        }
                                    }
                                }
                            } else {
                                onToast("Picture removed", null)
                            }
                        }
                        is WriteResult.Refused -> onToast(res.message, null)
                    }
                    avatarBusy = false
                }
            },
        )

        ConnectPhoneSheet(
            visible = connectPhoneOpen,
            credentials = credentials,
            api = api,
            devices = devices,
            writeRefusedReason = writeRefused,
            onPollDevices = { loadDevices(quiet = true) },
            onToast = { msg -> onToast(msg, null) },
            onDismiss = {
                connectPhoneOpen = false
                scope.launch { loadDevices(quiet = true) }
            },
        )

        ZkConfirmSheet(
            visible = signOutConfirmOpen,
            title = "Sign out?",
            message = "This phone forgets its token. To sign in again, scan a pairing code from Zirkular on the web.",
            confirmLabel = "Sign out",
            onConfirm = {
                signOutConfirmOpen = false
                onSignOut()
            },
            onDismiss = { signOutConfirmOpen = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemberHero(
    member: Member,
    isMe: Boolean,
    avatarBusy: Boolean,
    now: Long,
    onAvatarClick: () -> Unit,
) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = ZkDimens.page, end = ZkDimens.page, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isMe) {
            Box(
                Modifier
                    .size(76.dp)
                    .clickable(enabled = !avatarBusy, role = Role.Button, onClickLabel = "Change picture", onClick = onAvatarClick)
                    .semantics { contentDescription = "Change picture" },
            ) {
                Box(Modifier.alpha(if (avatarBusy) 0.45f else 1f)) {
                    ZkAvatar(member, size = 76.dp)
                }
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(28.dp)
                        .zkFloating(CircleShape, lift = 0.4f),
                    contentAlignment = Alignment.Center,
                ) {
                    ZkIcon(ZkIcons.Camera, tint = c.t1, size = 15.dp)
                }
            }
        } else {
            ZkAvatar(member, size = 76.dp)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            ZkText(member.name, style = Zk.type.title, maxLines = 2)
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MetaTag(
                    icon = if (member.isAgent) ZkIcons.Sparkles else ZkIcons.UserRound,
                    label = if (member.isAgent) "Agent" else memberRoleLabel(member),
                )
                val revokedAt = member.revokedAt
                if (revokedAt != null && revokedAt > 0L) {
                    MetaTag(icon = ZkIcons.KeyRound, label = "Token revoked ${relShort(revokedAt, now)}")
                } else if (member.createdAt > 0L) {
                    MetaTag(icon = null, label = "Joined ${relShort(member.createdAt, now)}")
                }
            }
        }
    }
}

@Composable
private fun MetaTag(icon: ImageVector?, label: String) {
    val c = Zk.colors
    Row(
        Modifier
            .height(26.dp)
            .clip(CircleShape)
            .background(c.wash)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            ZkIcon(icon, tint = c.t3, size = 14.dp)
            Spacer(Modifier.width(5.dp))
        }
        ZkText(label, style = Zk.type.secondary, color = c.t2)
    }
}

@Composable
private fun ClaimIssueRow(issue: Issue, now: Long, onClick: () -> Unit) {
    val claim = issue.claim ?: return
    val stale = isClaimStale(claim, now)
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ZkDimens.row)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ZkDimens.page, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                if (stale) {
                    Box(Modifier.size(8.dp).clip(CircleShape).border(1.5.dp, c.t4, CircleShape))
                } else {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(c.t2))
                }
            }
        }
        Column(Modifier.weight(1f)) {
            ZkText(issue.title, color = if (stale) c.t3 else c.t1)
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (stale) {
                    Box(
                        Modifier
                            .padding(end = 6.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(c.sel)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    ) {
                        ZkText("Stale", style = Zk.type.caption.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium), color = c.t3)
                    }
                }
                val sub = buildString {
                    append(issue.key)
                    claim.label?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                    append(" · renewed ")
                    append(relSpelled(claim.renewedAt, now))
                }
                ZkText(sub, style = Zk.type.secondary, color = c.t3)
            }
        }
    }
}

@Composable
private fun WaitingRequestRow(request: AgentRequest, now: Long, onClick: () -> Unit) {
    val kind = requestKind(request)
    ZkRow(
        title = request.title,
        subtitle = "${request.issueKey} · ${kind.label.lowercase()} · ${rel(request.createdAt, now)}",
        leading = {
            ZkIcon(MemberIcons.forRequestKind(kind.iconName), tint = Zk.colors.t2, size = 16.dp)
        },
        onClick = onClick,
    )
}

@Composable
private fun AssignedIssueRow(issue: Issue, onClick: () -> Unit) {
    val status = IssueStatus.entries.firstOrNull { it.wire == issue.status } ?: IssueStatus.Todo
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ZkDimens.row)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ZkDimens.page, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusGlyph(status = status, size = 18.dp)
        Spacer(Modifier.width(12.dp))
        ZkText(
            text = issue.key,
            modifier = Modifier.widthIn(min = 56.dp),
            style = Zk.type.secondary,
            color = Zk.colors.t3,
        )
        Spacer(Modifier.width(8.dp))
        ZkText(issue.title, Modifier.weight(1f))
    }
}

@Composable
private fun DeviceRow(
    device: Device,
    now: Long,
    confirming: Boolean,
    busy: Boolean,
    enabled: Boolean,
    onConfirmingChange: (Boolean) -> Unit,
    onRevoke: () -> Unit,
) {
    val c = Zk.colors
    val subtitle = buildString {
        append(platformLabel(device.platform))
        append(" · ")
        if (device.current) {
            append("this phone")
        } else {
            val last = device.lastUsedAt ?: device.createdAt
            append("last used ")
            append(relSpelled(last, now))
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .padding(horizontal = ZkDimens.page, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(36.dp).clip(CircleShape).background(c.wash),
            contentAlignment = Alignment.Center,
        ) {
            ZkIcon(ZkIcons.Smartphone, tint = c.t2, size = 18.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            ZkText(device.name)
            ZkText(subtitle, style = Zk.type.secondary, color = c.t3)
        }
        Spacer(Modifier.width(10.dp))
        InlineRevokeConfirm(
            triggerLabel = "Revoke",
            confirming = confirming,
            onConfirmingChange = onConfirmingChange,
            onConfirm = onRevoke,
            small = true,
            enabled = enabled,
            busy = busy,
        )
    }
}

@Composable
private fun ZoneBlock(
    title: String,
    description: String,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = ZkDimens.page).padding(top = 22.dp)) {
        ZkDivider()
        Spacer(Modifier.height(16.dp))
        ZkText(title, style = Zk.type.label.copy(fontWeight = FontWeight.SemiBold))
        Spacer(Modifier.height(3.dp))
        ZkText(description, style = Zk.type.secondary, color = Zk.colors.t3, maxLines = 3)
        Spacer(Modifier.height(12.dp))
        content()
    }
}
