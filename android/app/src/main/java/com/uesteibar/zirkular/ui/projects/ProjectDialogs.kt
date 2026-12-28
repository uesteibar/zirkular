package com.uesteibar.zirkular.ui.projects

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.isPersonal
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkOverlay
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkSendButton
import com.uesteibar.zirkular.ui.components.ZkSheet
import com.uesteibar.zirkular.ui.components.ZkSheetBody
import com.uesteibar.zirkular.ui.components.ZkSheetHeader
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTextField
import com.uesteibar.zirkular.ui.components.ZkToastHost
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.components.isRoomShort
import com.uesteibar.zirkular.ui.components.rememberSheetQuery
import com.uesteibar.zirkular.ui.drafts.SentAs
import com.uesteibar.zirkular.ui.drafts.sendAs
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.TableBar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.inbox.AnswerEditorField
import com.uesteibar.zirkular.ui.pickers.asToaster
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.ZkLift
import com.uesteibar.zirkular.ui.theme.zkFloating

private const val ICON_GRID_COLUMNS = 6
private const val EPIC_NAME_MAX = 80
private const val DESCRIPTION_LABEL = "Description"
private const val DESCRIPTION_PLACEHOLDER = "Description (optional)"
private val DESCRIPTION_MIN_HEIGHT = 48.dp
private const val DISABLED_ALPHA = 0.4f

/**
 * Full-height sheet for creating a project (`web/src/shell/ProjectDialogs.tsx`).
 * Key follows [suggestKey] until typed manually; invalid keys show the web's message and disable create.
 */
@Composable
fun NewProjectSheet(
    visible: Boolean,
    writeRefusedReason: String?,
    actions: ProjectActions,
    onCreated: (Project) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(visible) { mutableStateOf("") }
    var typedKey by rememberSaveable(visible) { mutableStateOf<String?>(null) }
    var busy by remember(visible) { mutableStateOf(false) }
    var serverError by remember(visible) { mutableStateOf<String?>(null) }
    val nameFocus = remember { FocusRequester() }

    val key = typedKey ?: suggestKey(name)
    val localError = projectKeyError(name, typedKey)
    val keyError = serverError ?: localError
    val canWrite = writeRefusedReason == null
    val ready = canWrite && name.isNotBlank() && validKey(key) && !busy

    fun submit() {
        if (!ready) return
        busy = true
        serverError = null
        actions.createProject(
            name = name,
            key = key,
            onCreated = { project ->
                busy = false
                onDismiss()
                onCreated(project)
            },
            onRefused = { msg ->
                busy = false
                serverError = msg
            },
        )
    }

    ZkSheet(
        visible = visible,
        onDismiss = { if (!busy) onDismiss() },
        header = {
            ZkSheetHeader(
                onClose = { if (!busy) onDismiss() },
                center = { ZkText("New project", style = Zk.type.heading) },
                action = { ZkSendButton(onClick = ::submit, enabled = ready, label = "Create project") },
            )
        },
        // It repeats the header's button, so a short screen does without it.
        footer = if (isRoomShort()) null else {
            {
                ZkButton(
                    label = "Create project",
                    onClick = ::submit,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = ready,
                    busy = busy,
                )
            }
        },
    ) {
        LaunchedEffect(visible) {
            if (visible) runCatching { nameFocus.requestFocus() }.getOrNull()
        }
        ZkSheetBody(Modifier.verticalScroll(rememberScrollState())) {
            ZkWriteDisabledNote(writeRefusedReason, Modifier.padding(bottom = 12.dp))
            ZkTextField(
                value = name,
                onValueChange = {
                    name = it
                    serverError = null
                },
                label = "Name",
                placeholder = "Project name",
                enabled = canWrite && !busy,
                focusRequester = nameFocus,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Next,
                ),
            )
            Spacer(Modifier.height(16.dp))
            ZkTextField(
                value = key,
                onValueChange = {
                    typedKey = cleanKey(it)
                    serverError = null
                },
                label = "Key",
                placeholder = "KEY",
                enabled = canWrite && !busy,
                error = keyError,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            if (keyError == null) {
                Spacer(Modifier.height(6.dp))
                ZkText(
                    text = projectKeyNote(key),
                    modifier = Modifier.padding(horizontal = 4.dp),
                    style = Zk.type.secondary,
                    color = Zk.colors.t3,
                    maxLines = 3,
                )
            }
        }
    }
}

private val SentAsSaver = listSaver<SentAs?, String>(
    save = { sent -> sent?.let { listOf(it.key) + it.of }.orEmpty() },
    restore = { saved -> saved.firstOrNull()?.let { SentAs(it, saved.drop(1)) } },
)

/**
 * Full-height sheet for creating an epic inside a project (`web/src/shell/EpicUi.tsx`).
 */
@Composable
fun NewEpicSheet(
    visible: Boolean,
    project: Project?,
    replica: Replica,
    credentials: Credentials?,
    writeRefusedReason: String?,
    actions: ProjectActions,
    onCreated: (Epic) -> Unit,
    onDismiss: () -> Unit,
) {
    val projectId = project?.id
    var name by rememberSaveable(visible, projectId) { mutableStateOf("") }
    var description by rememberSaveable(visible, projectId) { mutableStateOf("") }
    // Kept as long as the typed text is: a second try of the same writes nothing (law 40).
    var sent by rememberSaveable(visible, projectId, stateSaver = SentAsSaver) { mutableStateOf<SentAs?>(null) }
    var busy by remember(visible, projectId) { mutableStateOf(false) }
    var error by remember(visible, projectId) { mutableStateOf<String?>(null) }
    var writing by remember { mutableStateOf<EditorState?>(null) }
    val nameFocus = remember { FocusRequester() }

    val canWrite = writeRefusedReason == null
    val ready = canWrite && projectId != null && name.isNotBlank() && !busy

    fun submit() {
        val pid = projectId ?: return
        if (!ready || !actions.takesDescription(description)) return
        busy = true
        error = null
        val sending = sendAs(sent, listOf(pid, name.trim(), description.trim()))
        sent = sending
        actions.createEpic(
            projectId = pid,
            name = name,
            description = description,
            sendKey = sending.key,
            onCreated = { epic ->
                busy = false
                onDismiss()
                onCreated(epic)
            },
            onRefused = { msg ->
                busy = false
                error = msg
            },
        )
    }

    ZkSheet(
        visible = visible && project != null,
        onDismiss = { if (!busy) onDismiss() },
        header = {
            ZkSheetHeader(
                onClose = { if (!busy) onDismiss() },
                center = { ZkText("New epic", style = Zk.type.heading) },
                action = { ZkSendButton(onClick = ::submit, enabled = ready, label = "Create epic") },
            )
        },
        footer = { NewEpicControls(actions, writing, ready, busy, onCreate = ::submit) },
    ) {
        LaunchedEffect(visible, projectId) {
            if (visible && projectId != null) runCatching { nameFocus.requestFocus() }.getOrNull()
        }
        ZkSheetBody(Modifier.verticalScroll(rememberScrollState())) {
            if (project != null) {
                ZkText(
                    text = "in ${project.name}",
                    modifier = Modifier.padding(start = 4.dp, bottom = 12.dp),
                    style = Zk.type.secondary,
                    color = Zk.colors.t3,
                )
            }
            ZkWriteDisabledNote(writeRefusedReason, Modifier.padding(bottom = 12.dp))
            ZkTextField(
                value = name,
                onValueChange = {
                    name = it.take(EPIC_NAME_MAX)
                    error = null
                },
                label = "Name",
                placeholder = "Epic name",
                enabled = canWrite && !busy,
                error = error,
                focusRequester = nameFocus,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Next,
                ),
            )
            Spacer(Modifier.height(16.dp))
            DescriptionField(
                id = "new-epic-$projectId",
                value = description,
                onChange = { description = it },
                onWriting = { writing = it },
                enabled = canWrite && !busy,
                replica = replica,
                credentials = credentials,
            )
        }
    }
}

/** What sits above the keyboard in New epic. */
@Composable
private fun NewEpicControls(actions: ProjectActions, writing: EditorState?, ready: Boolean, busy: Boolean, onCreate: () -> Unit) {
    Column {
        SheetToasts(actions)
        TableBar(writing, actions.toastState.asToaster())
        // It repeats the header's button, so a short screen does without it.
        if (!isRoomShort()) ZkButton("Create epic", onClick = onCreate, modifier = Modifier.fillMaxWidth(), enabled = ready, busy = busy)
    }
}

/** An epic's description in the app's editor, under its label. */
@Composable
private fun DescriptionField(
    id: String,
    value: String,
    onChange: (String) -> Unit,
    onWriting: (EditorState?) -> Unit,
    enabled: Boolean,
    replica: Replica,
    credentials: Credentials?,
    focusOnOpen: Boolean = false,
) {
    ZkText(DESCRIPTION_LABEL, Modifier.padding(start = 4.dp, bottom = 6.dp), style = Zk.type.secondary, color = Zk.colors.t3)
    AnswerEditorField(id, value, onChange, onWriting, DESCRIPTION_PLACEHOLDER, enabled, DESCRIPTION_MIN_HEIGHT, replica, credentials, focusOnOpen)
}

/** The shell's toasts are under a sheet: it shows them itself, above its controls. */
@Composable
private fun SheetToasts(actions: ProjectActions) = ZkToastHost(actions.toastState, bottomPadding = 8.dp, isOverlay = true)

/**
 * Compact bottom card for editing an epic's description. One that is too long stays in it, unsent.
 */
@Composable
fun EpicDescriptionSheet(
    epic: Epic?,
    replica: Replica,
    credentials: Credentials?,
    writeRefusedReason: String?,
    actions: ProjectActions,
    onDismiss: () -> Unit,
) {
    val visible = epic != null
    val stored = epic?.description.orEmpty()
    var value by rememberSaveable(visible, stored) { mutableStateOf(stored) }
    var writing by remember { mutableStateOf<EditorState?>(null) }
    val canWrite = writeRefusedReason == null

    fun commit() {
        if (!canWrite || epic == null || !actions.takesDescription(value)) return
        onDismiss()
        actions.describeEpic(epic, value)
    }

    EditCard(
        visible = visible,
        title = "Epic description",
        writeRefusedReason = writeRefusedReason,
        canSave = canWrite,
        onSave = ::commit,
        onDismiss = onDismiss,
        toasts = { SheetToasts(actions) },
        bar = { TableBar(writing, actions.toastState.asToaster()) },
    ) {
        DescriptionField(
            id = "epic-${epic?.id}",
            value = value,
            onChange = { value = it },
            onWriting = { writing = it },
            enabled = canWrite,
            replica = replica,
            credentials = credentials,
            focusOnOpen = visible,
        )
    }
}

/**
 * Compact bottom card for renaming a project/epic.
 */
@Composable
fun TextEditCardSheet(
    visible: Boolean,
    title: String,
    fieldLabel: String,
    initialValue: String,
    placeholder: String,
    maxLength: Int,
    writeRefusedReason: String?,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by rememberSaveable(visible, initialValue) { mutableStateOf(initialValue) }
    val focus = remember { FocusRequester() }
    val canWrite = writeRefusedReason == null
    val canSave = canWrite && value.isNotBlank()

    fun commit() {
        if (!canSave) return
        onDismiss()
        onSave(value)
    }

    EditCard(visible, title, writeRefusedReason, canSave, ::commit, onDismiss) {
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() }.getOrNull() }
        ZkTextField(
            value = value,
            onValueChange = { value = it.take(maxLength) },
            label = fieldLabel,
            placeholder = placeholder,
            enabled = canWrite,
            focusRequester = focus,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { commit() }),
        )
    }
}

/** The card of a small edit at the bottom of the screen: a title, a field that scrolls when it is long, Cancel and Save. */
@Composable
private fun EditCard(
    visible: Boolean,
    title: String,
    writeRefusedReason: String?,
    canSave: Boolean,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    toasts: @Composable () -> Unit = {},
    bar: @Composable () -> Unit = {},
    field: @Composable ColumnScope.() -> Unit,
) {
    ZkOverlay(visible, onDismiss) { transition ->
        val c = Zk.colors
        val p by transition.animateFloat(
            { if (targetState) spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 600f) else tween(160) },
            label = "editCard",
        ) { if (it) 1f else 0f }
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = p }
                    .background(c.scrim)
                    .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
            )
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.systemBars)
                    .imePadding()
                    .padding(12.dp)
                    .graphicsLayer {
                        alpha = p
                        translationY = (1f - p) * 24.dp.toPx()
                    }
                    .fillMaxWidth(),
            ) {
                toasts()
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .zkFloating(RoundedCornerShape(ZkDimens.cardRadius), lift = ZkLift.Card)
                        .clickable(remember { MutableInteractionSource() }, null) {}
                        .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 16.dp),
                ) {
                    EditCardContent(title, writeRefusedReason, field) { EditCardControls(canSave, onSave, onDismiss, bar) }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.EditCardContent(
    title: String,
    writeRefusedReason: String?,
    field: @Composable ColumnScope.() -> Unit,
    controls: @Composable () -> Unit,
) {
    ZkText(title, style = Zk.type.heading, maxLines = 2)
    Spacer(Modifier.height(12.dp))
    ZkWriteDisabledNote(writeRefusedReason, Modifier.padding(bottom = 10.dp))
    // On a short screen the buttons scroll with the field: held in place, they would leave it no room.
    val short = isRoomShort()
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        field()
        if (short) controls()
    }
    if (!short) controls()
}

@Composable
private fun EditCardControls(canSave: Boolean, onSave: () -> Unit, onDismiss: () -> Unit, bar: @Composable () -> Unit) {
    bar()
    Spacer(Modifier.height(16.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ZkButton("Cancel", onClick = onDismiss, modifier = Modifier.weight(1f), kind = ZkButtonKind.Secondary)
        ZkButton("Save", onClick = onSave, modifier = Modifier.weight(1f), enabled = canSave)
    }
}

/**
 * Linear picker card for changing a shared project's icon (`web/src/shell/IconPicker.tsx`).
 */
@Composable
fun ProjectIconPicker(
    visible: Boolean,
    open: Boolean,
    project: Project?,
    writeRefusedReason: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val active = visible && project != null && !isPersonal(project)
    var query by rememberSheetQuery(open)
    val current = project?.icon?.takeIf { it.isNotEmpty() } ?: DEFAULT_PROJECT_ICON
    val found = remember(query) { findProjectIcons(query) }
    val rows = remember(found) { found.chunked(ICON_GRID_COLUMNS) }
    val canWrite = writeRefusedReason == null

    ZkPickerCard(
        visible = active,
        title = "Project icon",
        onDismiss = onDismiss,
        query = query,
        onQueryChange = { query = it },
        searchPlaceholder = "Search icons",
        autoFocus = false,
    ) {
        if (writeRefusedReason != null) {
            item("refused") {
                ZkWriteDisabledNote(writeRefusedReason, Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            }
        }
        if (found.isEmpty()) {
            item("empty") {
                ZkText(
                    text = "No icon matches “${query.trim()}”",
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
                    style = Zk.type.secondary,
                    color = Zk.colors.t3,
                )
            }
        } else {
            items(rows.size, key = { "row-$it-${rows[it].first()}" }) { idx ->
                val row = rows[idx]
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 3.dp)
                        .then(if (!canWrite) Modifier.alpha(DISABLED_ALPHA) else Modifier),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    row.forEach { iconName ->
                        val isSelected = iconName == current
                        IconGridCell(
                            iconName = iconName,
                            selected = isSelected,
                            enabled = canWrite,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onPick(iconName)
                                onDismiss()
                            },
                        )
                    }
                    repeat(ICON_GRID_COLUMNS - row.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        item("footer") {
            val c = Zk.colors
            Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                ZkDivider(Modifier.padding(horizontal = 12.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ZkText("Everyone sees it", Modifier.weight(1f), style = Zk.type.secondary, color = c.t3)
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .then(if (!canWrite) Modifier.alpha(DISABLED_ALPHA) else Modifier)
                            .clickable(enabled = canWrite, role = Role.Button) {
                                onPick(DEFAULT_PROJECT_ICON)
                                onDismiss()
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ZkIcon(ZkIcons.RotateCcw, tint = c.t2, size = 14.dp)
                        Spacer(Modifier.width(6.dp))
                        ZkText("Default", style = Zk.type.secondary, color = c.t1)
                    }
                }
            }
        }
    }
}

@Composable
private fun IconGridCell(
    iconName: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = Zk.colors
    val shape = RoundedCornerShape(12.dp)
    val label = iconLabel(iconName)
    Box(
        modifier
            .height(48.dp)
            .clip(shape)
            .then(
                if (selected) {
                    Modifier.background(c.sel).border(1.dp, c.line2, shape)
                } else {
                    Modifier
                },
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        ZkIcon(
            icon = projectIconVector(iconName),
            tint = if (selected) c.t1 else c.t2,
            size = 20.dp,
        )
    }
}

@Composable
fun DeleteProjectConfirmSheet(
    project: Project?,
    issueCount: Int,
    onConfirm: (Project) -> Unit,
    onDismiss: () -> Unit,
) {
    ZkConfirmSheet(
        visible = project != null,
        title = if (project != null) "Delete ${project.name}?" else "",
        message = project?.let { deleteProjectMessage(it, issueCount) },
        confirmLabel = "Delete project",
        onConfirm = { project?.let(onConfirm) },
        onDismiss = onDismiss,
    )
}

@Composable
fun DeleteEpicConfirmSheet(
    epic: Epic?,
    projectName: String?,
    issueCount: Int,
    onConfirm: (Epic) -> Unit,
    onDismiss: () -> Unit,
) {
    ZkConfirmSheet(
        visible = epic != null,
        title = if (epic != null) "Delete epic ${epic.name}?" else "",
        message = epic?.let { deleteEpicMessage(projectName, issueCount) },
        confirmLabel = "Delete epic",
        onConfirm = { epic?.let(onConfirm) },
        onDismiss = onDismiss,
    )
}
