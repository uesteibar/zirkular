package com.uesteibar.zirkular.ui.members

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.ConnectCode
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.shell.Person
import com.uesteibar.zirkular.ui.shell.Step
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.zkFloating
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val COPIED_RESET_MS = 1_400L

/**
 * What the sheet needs to offer the next step of Get started. [writing]: a New issue is open under it. [take]
 * runs after the sheet closed.
 */
class ConnectNext(val person: Person, val severalWorkspaces: Boolean, val writing: Boolean, val take: (Step, Member) -> Unit)

/**
 * "Connect an agent" bottom sheet (`web/src/shell/ConnectSheet.tsx` + `05-connect-agent-light.png`).
 * Creates a one-time code (`POST /api/connect-codes`), builds the exact web prompt text, counts down,
 * supports "Set up by hand", and watches the live replica so it switches to the connected view as
 * soon as the agent redeems the code.
 */
@Composable
fun ConnectAgentSheet(
    visible: Boolean,
    credentials: Credentials,
    /** The name of the workspace the agent will join. */
    workspace: String,
    replica: ReplicaStore,
    api: ZirkularApi,
    onOpenMember: (String) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
    next: ConnectNext,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val replicaState by replica.state.collectAsStateWithLifecycle()
    val writeRefusedReason = replicaState.writeRefusedReason

    var savedCode by rememberSaveable(visible) { mutableStateOf<String?>(null) }
    var savedExpiresAt by rememberSaveable(visible) { mutableLongStateOf(0L) }
    val code = savedCode?.let { ConnectCode(it, savedExpiresAt) }
    var problem by remember(visible) { mutableStateOf<String?>(null) }
    var attempt by rememberSaveable(visible) { mutableIntStateOf(0) }
    var fetchedAttempt by rememberSaveable(visible) { mutableIntStateOf(-1) }
    var copied by remember(visible) { mutableStateOf(false) }
    var showAll by rememberSaveable(visible) { mutableStateOf(false) }
    var byHand by rememberSaveable(visible) { mutableStateOf(false) }

    var knownMemberIds by rememberSaveable(visible) { mutableStateOf<ArrayList<String>?>(null) }
    // Until the replica is caught up, who was there is not known.
    LaunchedEffect(visible, replicaState.caughtUp) {
        if (visible && replicaState.caughtUp && knownMemberIds == null) knownMemberIds = ArrayList(replicaState.view.members.keys)
    }
    val joined = if (visible) newAgent(replicaState.view.members, knownMemberIds) else null

    LaunchedEffect(visible, attempt) {
        if (!visible) return@LaunchedEffect
        if (writeRefusedReason != null) return@LaunchedEffect
        if (fetchedAttempt == attempt && savedCode != null) return@LaunchedEffect
        savedCode = null
        problem = null
        runCatching { api.createConnectCode(credentials) }
            .onSuccess {
                savedCode = it.code
                savedExpiresAt = it.expiresAt
                fetchedAttempt = attempt
            }
            .onFailure { problem = it.message ?: "Could not create a code" }
    }

    val now = rememberClockMillis(1_000L)
    val timer = code?.let { countdown(it.expiresAt, now) }
    val expired = timer?.expired == true
    val address = credentials.server.trimEnd('/')
    val codeText = code?.code ?: "········"
    val promptText = remember(address, workspace, codeText, code?.expiresAt) {
        connectPrompt(address = address, workspace = workspace, code = codeText, expiresAt = code?.expiresAt)
    }

    MemberBottomSheet(
        visible = visible,
        title = connectTitle(workspace, next.severalWorkspaces),
        onDismiss = onDismiss,
    ) {
        val c = Zk.colors
        when {
            joined != null -> {
                val says = joinedSays(replicaState.view, next.person, joined, workspace, next.writing)
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ZkAvatar(joined, size = 76.dp)
                    Spacer(Modifier.height(14.dp))
                    ZkText(says.heading, style = Zk.type.headline, align = TextAlign.Center, maxLines = 2)
                    Spacer(Modifier.height(6.dp))
                    ZkText(
                        says.text,
                        style = Zk.type.secondary,
                        color = c.t3,
                        maxLines = 4,
                        align = TextAlign.Center,
                    )
                    Spacer(Modifier.height(20.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val offer = says.offer
                        ZkButton(
                            label = if (offer == null) "Open profile" else "Done",
                            onClick = {
                                onDismiss()
                                if (offer == null) onOpenMember(joined.id)
                            },
                            modifier = Modifier.weight(1f),
                            kind = ZkButtonKind.Secondary,
                        )
                        ZkButton(
                            label = says.button ?: "Done",
                            onClick = {
                                onDismiss()
                                if (offer != null) next.take(offer, joined)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            writeRefusedReason != null && code == null -> {
                ZkWriteDisabledNote(writeRefusedReason)
            }
            problem != null -> {
                ZkText(problem!!, style = Zk.type.body, color = c.t2, maxLines = 4)
                Spacer(Modifier.height(16.dp))
                ZkButton(
                    label = "Try again",
                    onClick = { attempt++ },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = writeRefusedReason == null,
                )
            }
            else -> {
                ZkText(
                    text = "Paste this into your agent. It connects itself and gets its own token.",
                    style = Zk.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp),
                    color = c.t2,
                    maxLines = 4,
                )
                Spacer(Modifier.height(12.dp))

                CodeBox(off = expired) {
                    ZkText(
                        text = codeText,
                        style = Zk.type.mono.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp),
                        color = c.t1,
                    )
                    Spacer(Modifier.height(2.dp))
                    ZkText(
                        text = when {
                            expired -> "Expired. Make a new one."
                            timer != null -> "One-time code · expires in ${timer.text}"
                            else -> "One-time code"
                        },
                        style = Zk.type.caption,
                        color = c.t3,
                    )
                }

                Spacer(Modifier.height(10.dp))

                // Prompt box with highlighted code and collapsible "Show all".
                val highlighted = remember(promptText, codeText, c) {
                    buildAnnotatedString {
                        append(promptText)
                        if (code != null) {
                            val idx = promptText.indexOf(codeText)
                            if (idx >= 0) {
                                addStyle(
                                    SpanStyle(
                                        background = c.sel,
                                        color = c.t1,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    idx,
                                    idx + codeText.length,
                                )
                            }
                        }
                    }
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(c.wash)
                        .animateContentSize()
                        .then(if (showAll) Modifier else Modifier.heightIn(max = 136.dp)),
                ) {
                    BasicText(
                        text = highlighted,
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (expired) 0.4f else 1f)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        style = Zk.type.mono.copy(fontSize = 12.5.sp, lineHeight = 19.sp, color = c.t2),
                    )
                    if (!showAll) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(56.dp)
                                .background(Brush.verticalGradient(listOf(Color.Transparent, c.wash))),
                        )
                        Box(
                            Modifier
                                .align(Alignment.BottomEnd)
                                .padding(10.dp)
                                .zkFloating(CircleShape, lift = 0.25f)
                                .clickable(role = Role.Button) { showAll = true }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            ZkText("Show all", style = Zk.type.caption.copy(fontWeight = FontWeight.Medium), color = c.t2)
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                if (expired) {
                    if (writeRefusedReason != null) {
                        ZkWriteDisabledNote(writeRefusedReason, Modifier.padding(bottom = 8.dp))
                    }
                    ZkButton(
                        label = "New code",
                        onClick = { attempt++ },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = writeRefusedReason == null,
                    )
                } else {
                    ZkButton(
                        label = if (copied) "Copied" else "Copy prompt",
                        icon = if (copied) ZkIcons.Check else ZkIcons.Copy,
                        enabled = code != null,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val ok = copyToClipboard(context, "Connect agent prompt", promptText)
                            if (!ok) {
                                onToast("Copy failed")
                            } else {
                                copied = true
                                scope.launch {
                                    delay(COPIED_RESET_MS)
                                    copied = false
                                }
                            }
                        },
                    )
                }

                WaitingStatusRow(
                    text = if (expired) "Code expired" else "Waiting for the agent",
                    pulsing = !expired,
                )

                // "Set up by hand" disclosure
                val rotation by animateFloatAsState(if (byHand) 90f else 0f, label = "handChevron")
                Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.Center) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { byHand = !byHand }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ZkIcon(ZkIcons.ChevronRight, Modifier.rotate(rotation), tint = c.t3, size = 16.dp)
                        Spacer(Modifier.width(6.dp))
                        ZkText("Set up by hand", style = Zk.type.secondary.copy(fontSize = 14.sp), color = c.t3)
                    }
                }

                AnimatedVisibility(
                    visible = byHand,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    val mcp = remember(address) { mcpConfigSnippet(address) }
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        HandField(
                            label = "Address",
                            copyText = address,
                            copyToast = "Address copied",
                            off = expired,
                            onToast = onToast,
                        ) {
                            ZkText(address, style = Zk.type.mono, color = c.t1, maxLines = 3)
                        }
                        Spacer(Modifier.height(10.dp))
                        HandField(
                            label = "One-time code",
                            copyText = codeText,
                            copyToast = "Code copied",
                            off = expired || code == null,
                            onToast = onToast,
                        ) {
                            ZkText(
                                codeText,
                                style = Zk.type.mono.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp),
                                color = c.t1,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        HandField(
                            label = "MCP config",
                            copyText = mcp,
                            copyToast = "Config copied",
                            off = expired,
                            onToast = onToast,
                        ) {
                            BasicText(
                                text = mcp,
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                style = Zk.type.mono.copy(fontSize = 12.sp, lineHeight = 18.sp, color = c.t2),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HandField(
    label: String,
    copyText: String,
    copyToast: String,
    off: Boolean,
    onToast: (String) -> Unit,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    ZkText(label, style = Zk.type.secondary, color = Zk.colors.t3)
    Spacer(Modifier.height(6.dp))
    CodeBox(
        off = off,
        trailing = {
            PillActionButton(
                label = "Copy",
                icon = ZkIcons.Copy,
                small = true,
                enabled = !off,
                onClick = {
                    val ok = copyToClipboard(context, label, copyText)
                    onToast(if (ok) copyToast else "Copy failed")
                },
            )
        },
    ) {
        content()
    }
}
