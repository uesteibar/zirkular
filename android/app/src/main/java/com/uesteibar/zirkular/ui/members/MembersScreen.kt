package com.uesteibar.zirkular.ui.members

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.activeMembers
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkLargeTitleScaffold
import com.uesteibar.zirkular.ui.components.ZkReplicaOfflineState
import com.uesteibar.zirkular.ui.components.ZkRow
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.shell.PillClearance
import com.uesteibar.zirkular.ui.theme.Zk
import kotlinx.coroutines.launch

/**
 * Members list (`members`): active humans and agents grouped, no revoked members listed
 * (approved ZIR-88 design `02-members-dark.png` + `web/src/views/Members.tsx`).
 */
@Composable
fun MembersScreen(
    meId: String,
    replica: ReplicaStore,
    onOpenMember: (String) -> Unit,
    onInviteHuman: () -> Unit,
    onConnectAgent: () -> Unit,
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val now = rememberClockMillis(60_000L)

    val topActions = listOf(
        ZkAction(MemberIcons.UserRoundPlus, "Invite a human", onInviteHuman),
        ZkAction(ZkIcons.Plug, "Connect an agent", onConnectAgent),
    )

    if (state.ready) {
        val view = state.view
        val humans = activeMembers(view, "human")
        val agents = activeMembers(view, Member.KIND_AGENT)
        if (humans.isNotEmpty() || agents.isNotEmpty()) {
            ZkLargeTitleScaffold(
                title = "Members",
                actions = topActions,
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                item(key = "sec-humans") {
                    ZkSectionHeader(title = "Humans", count = humans.size)
                }
                items(humans, key = { it.id }) { member ->
                    MemberListRow(
                        replica = view,
                        member = member,
                        meId = meId,
                        now = now,
                        onClick = { onOpenMember(member.id) },
                    )
                }
                item(key = "div-agents") {
                    Spacer(Modifier.height(8.dp))
                    ZkDivider()
                }
                item(key = "sec-agents") {
                    ZkSectionHeader(title = "Agents", count = agents.size)
                }
                if (agents.isEmpty()) {
                    item(key = "empty-agents") {
                        NoAgents(onConnectAgent)
                    }
                } else {
                    items(agents, key = { it.id }) { member ->
                        MemberListRow(
                            replica = view,
                            member = member,
                            meId = meId,
                            now = now,
                            onClick = { onOpenMember(member.id) },
                        )
                    }
                }
                item(key = "clearance") {
                    PillClearance()
                }
            }
            return
        }
    }

    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        ZkTopBar(title = "Members", actions = topActions)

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
            else -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ZkEmptyState(ZkIcons.Users, "No members yet")
                }
            }
        }
    }
}

/** The Agents group of a workspace that has none, with the way to the first one. */
@Composable
private fun NoAgents(onConnectAgent: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            ZkText("No agents yet")
            ZkText(
                "An agent joins with a prompt you paste into it.",
                style = Zk.type.secondary,
                color = Zk.colors.t3,
                maxLines = 3,
            )
        }
        ZkButton("Connect an agent", onConnectAgent)
    }
}

@Composable
private fun MemberListRow(
    replica: Replica,
    member: Member,
    meId: String,
    now: Long,
    onClick: () -> Unit,
) {
    val waiting = if (member.isAgent) {
        replica.requests.values.count { it.from == member.id && it.state == AgentRequest.PENDING }
    } else {
        0
    }
    ZkRow(
        title = member.name,
        subtitle = memberRowSubtitle(replica, member, meId, now),
        leading = {
            Box(Modifier.padding(end = 12.dp)) {
                ZkAvatar(member, size = 34.dp)
            }
        },
        trailing = if (waiting > 0) {
            { ZkText("$waiting waiting", style = Zk.type.secondary, color = Zk.colors.t3) }
        } else {
            null
        },
        onClick = onClick,
    )
}
