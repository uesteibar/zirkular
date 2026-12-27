@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.uesteibar.zirkular.ui.editor

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.UndoKey
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.undoKey
import com.uesteibar.zirkular.ui.files.FileMedia
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.markdown.Checkbox
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.markdown.copyCodeActions
import com.uesteibar.zirkular.ui.markdown.onTapOnly
import com.uesteibar.zirkular.ui.markdown.rememberCodeCopy
import com.uesteibar.zirkular.ui.theme.Zk
import kotlin.math.roundToInt

private val BLOCK_GAP = 10.dp
private val LIST_INDENT = 22.dp
private const val ALT_OF_PICTURE = "!\\[([^\\]\\n]*)\\]"

/**
 * The text of a description or a comment, edited as it is read: the same blocks the reader draws, each with
 * the caret in it. Looks are the reader's, so that a tap changes nothing but where the caret is.
 * [followLinks] makes a tap on a chip follow it, and [openUrls] a tap on a link open it and, while nothing in the
 * editor has the focus, a tap on code copy it.
 * [onPicture] gets a picture that was pasted or dropped into a field.
 */
@Composable
fun RichEditor(
    state: EditorState,
    replica: Replica,
    credentials: Credentials?,
    links: MarkdownLinks,
    followLinks: Boolean = true,
    openUrls: Boolean = false,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    onPicture: ((Uri) -> Unit)? = null,
    style: TextStyle = Zk.type.body,
) {
    val blocks = state.doc.blocks
    Column(modifier.fillMaxWidth().onPreInterceptKeyBeforeSoftKeyboard { undoKey(state, it) }, verticalArrangement = Arrangement.spacedBy(BLOCK_GAP)) {
        val depths = depthsOf(blocks)
        blocks.forEachIndexed { i, block ->
            val hint = if (blocks.size == 1) placeholder else null
            Box(Modifier.padding(start = LIST_INDENT * depths[i])) {
                Block(state, blocks, i, block, replica, credentials, links, followLinks, openUrls, hint, onPicture, style)
            }
            state.uploads.filter { it.afterBlockId == block.id }.forEach { UploadStandIn(it.name) }
        }
    }
}

/**
 * While a field of the editor has the caret its undo keys are the editor's, with something to undo or not: the
 * keyboard would answer them from its own memory, which holds the words of other fields.
 */
private fun undoKey(editor: EditorState, event: KeyEvent): Boolean {
    val asked = event.undoKey ?: return false
    if (editor.focusedId == null) return false
    if (event.type == KeyEventType.KeyDown) {
        when (asked) {
            UndoKey.Undo -> editor.undo()
            UndoKey.Redo -> editor.redo()
        }
    }
    return true
}

@Composable
private fun Block(
    state: EditorState,
    blocks: List<EditorBlock>,
    i: Int,
    block: EditorBlock,
    r: Replica,
    creds: Credentials?,
    links: MarkdownLinks,
    followLinks: Boolean,
    openUrls: Boolean,
    placeholder: String?,
    onPicture: ((Uri) -> Unit)?,
    style: TextStyle,
) {
    val c = Zk.colors
    val picture = block.picture()
    val field = @Composable { s: TextStyle, hint: String?, mod: Modifier ->
        BlockField(state, block, s, r, links, followLinks, openUrls, hint, onPicture, mod)
    }
    when {
        picture != null -> {
            val alt = Regex(ALT_OF_PICTURE).find(block.text)?.groupValues?.get(1).orEmpty()
            FileMedia(r.files[picture] ?: state.uploaded[picture], alt, creds, links.onPicture)
        }
        block.kind == BlockKind.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(c.line))
        block.kind == BlockKind.Code -> {
            // While nobody writes, the whole block, padding included, copies its code on a tap, as the reader's does.
            // The press stays the field's, so a long press still selects and starts the writing.
            // Its TalkBack action is on the field itself (BlockField), so the field keeps its own click.
            val code = block.text.trimEnd('\n')
            val copy = rememberCodeCopy(links.onCode)
            val copies = { copiesCode(openUrls, editing = state.isFocused) && code.isNotBlank() }
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(c.wash, RoundedCornerShape(12.dp))
                    .pointerInput(code, openUrls) { onTapOnly({ copies() }) { copy(code) } }
                    .padding(12.dp),
            ) {
                field(Zk.type.mono.copy(color = c.t1), placeholder, Modifier)
            }
        }
        block.table != null -> EditorTableView(state, block.table, style, r, links, followLinks, openUrls, onPicture)
        block.kind == BlockKind.Heading -> field(style.copy(fontWeight = FontWeight.SemiBold), placeholder, Modifier)
        block.kind == BlockKind.Bullet -> Row(Modifier.fillMaxWidth()) {
            BasicText("•", Modifier.width(LIST_INDENT), style = style.copy(color = c.t3))
            field(style, placeholder, Modifier.weight(1f))
        }
        block.kind == BlockKind.Numbered -> Row(Modifier.fillMaxWidth()) {
            BasicText("${numberOf(blocks, i)}.", Modifier.width(LIST_INDENT), style = style.copy(color = c.t3))
            field(style, placeholder, Modifier.weight(1f))
        }
        block.kind == BlockKind.Task -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { state.check(block.id, !block.checked) }) {
                Checkbox(block.checked)
            }
            field(if (block.checked) style.copy(color = c.t3) else style, placeholder, Modifier.weight(1f))
        }
        block.kind == BlockKind.Quote -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(Modifier.width(2.dp).fillMaxHeight().background(c.line2))
            Spacer(Modifier.width(12.dp))
            field(style.copy(color = c.t2), placeholder, Modifier.weight(1f))
        }
        else -> field(style, placeholder, Modifier.fillMaxWidth())
    }
}

/** The layout of the drawn text, read by the tap gesture and observed by the mention atoms. */
internal class TextLayoutHolder {
    var layout: TextLayoutResult? by mutableStateOf(null)
}

@Composable
internal fun BlockField(
    editor: EditorState,
    block: EditorBlock,
    style: TextStyle,
    r: Replica,
    links: MarkdownLinks,
    followLinks: Boolean,
    openUrls: Boolean,
    placeholder: String?,
    onPicture: ((Uri) -> Unit)?,
    modifier: Modifier,
) {
    val c = Zk.colors
    val state = editor.field(block)
    val focus = remember(block.id) { FocusRequester() }
    val input = remember(block.id, block.kind) { BlockInput(block.id, block.kind, editor) }
    val look = InlineLook(c.wash, c.wash)
    val replica = rememberUpdatedState(r)
    val currentLinks = rememberUpdatedState(links)
    val output = remember(block.kind, c.isDark) { BlockOutput(block.kind, look) { replica.value } }
    val text = state.text.toString()
    val base = if (text.startsWith(LEAD)) LEAD.length else 0
    val plan = planBlock(block.kind, text.substring(base), r)
    val layout = remember(block.id) { TextLayoutHolder() }
    val copyCode = rememberCodeCopy(links.onCode)
    // While a tap copies, each code is also a TalkBack action, as in the reader.
    val codes = when {
        !copiesCode(openUrls, editing = editor.isFocused) -> emptyList()
        block.kind == BlockKind.Code -> listOf(block.text.trimEnd('\n')).filter { it.isNotBlank() }
        else -> plan.targets.filter { it.kind == ChipTargetKind.Code }.map { it.value }
    }
    // The words of a date are places in the block's Markdown: the field draws them where its plan puts them.
    val due = LocalDueMark.current?.takeIf { it.place.block == block.id && base + it.place.to <= text.length }
    val dueRange = due?.let { base + plan.visualAt(it.place.from) until base + plan.visualAt(it.place.to) }
    val dueModifier = Modifier.dueTap(due, layout, dueRange)
    val tap = if (followLinks || openUrls) {
        Modifier.pointerInput(block.id, output, followLinks, openUrls) {
            awaitTargetTap(layout, { tappable(output.targets, followLinks, openUrls, editing = editor.isFocused) }) {
                followChip(it, replica.value, currentLinks.value, copyCode)
            }
        }
    } else {
        Modifier
    }

    LaunchedEffect(state) {
        snapshotFlow { state.text to state.selection }.collect { editor.fieldChanged(block.id) }
    }
    val request = editor.focusRequest
    LaunchedEffect(request) {
        if (request != null && request.blockId == block.id) {
            val at = (LEAD.length + request.caret).coerceIn(LEAD.length, state.text.length)
            state.edit { selection = TextRange(at) }
            runCatching { focus.requestFocus() }
            editor.clearFocusRequest(request)
        }
    }
    BasicTextField(
        state = state,
        modifier = modifier
            .then(tap)
            .then(dueModifier)
            .semantics { if (codes.isNotEmpty()) customActions = copyCodeActions(codes, copyCode) }
            .focusRequester(focus)
            .onFocusChanged { editor.focusChanged(block.id, it.isFocused) }
            .then(if (onPicture != null) Modifier.contentReceiver(PictureReceiver(onPicture)) else Modifier),
        textStyle = style.copy(color = if (style.color == androidx.compose.ui.graphics.Color.Unspecified) c.t1 else style.color),
        cursorBrush = SolidColor(c.t1),
        lineLimits = TextFieldLineLimits.MultiLine(),
        inputTransformation = input,
        outputTransformation = output,
        onTextLayout = { getLayout -> layout.layout = getLayout() },
        keyboardOptions = KeyboardOptions(
            capitalization = if (block.kind == BlockKind.Code) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
            autoCorrectEnabled = block.kind != BlockKind.Code,
            keyboardType = KeyboardType.Text,
        ),
        decorator = TextFieldDecorator { inner ->
            Box(Modifier.dueWords({ layout.layout }, dueRange, due?.set == true, c)) {
                if (placeholder != null && state.text.length <= LEAD.length) {
                    ZkText(placeholder, style = style, color = c.t4)
                }
                inner()
                MentionAtoms(plan, r, layout.layout, base)
            }
        },
    )
}

/** Gives [onTarget] each tap on one of the [targets] of the drawn text, and leaves every other touch to what is under it. */
internal suspend fun PointerInputScope.awaitTargetTap(layout: TextLayoutHolder, targets: () -> List<ChipTarget>, onTarget: (ChipTarget) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(pass = PointerEventPass.Initial)
        val target = chipAt(layout.layout, targets(), down.position) ?: return@awaitEachGesture
        // A chip takes the whole touch. A link or a code leaves the press to the field.
        val link = target.kind == ChipTargetKind.Url || target.kind == ChipTargetKind.Code
        takeTap(down, takesPress = !link) { onTarget(target) }
    }
}

/**
 * Without [takesPress] the press stays with what is under it, so that a long press still places the caret and
 * selects, and only a tap is taken, as it ends.
 */
internal suspend fun AwaitPointerEventScope.takeTap(down: PointerInputChange, takesPress: Boolean, onTap: () -> Unit) {
    if (takesPress) down.consume()
    val up = waitForUpOrCancellation(pass = PointerEventPass.Initial) ?: return
    val moved = (up.position - down.position).getDistance() > viewConfiguration.touchSlop
    val held = up.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis
    val tapped = !moved && !held
    if (tapped || takesPress) up.consume()
    if (tapped) onTap()
}

private val MEMBER_ATOM_SIZE = 16.dp
private val PROJECT_ATOM_SIZE = 14.dp

private sealed interface MentionAtom {
    val label: String
    val size: Dp

    data class MemberAtom(val member: Member) : MentionAtom {
        override val label: String get() = ATOM_SLOT + member.short
        override val size: Dp get() = MEMBER_ATOM_SIZE
    }

    data class ProjectAtom(val project: Project) : MentionAtom {
        override val label: String get() = ATOM_SLOT + project.name
        override val size: Dp get() = PROJECT_ATOM_SIZE
    }
}

/**
 * Draws each mention's atom (a member's avatar or a project's icon) over the blank that leads its chip,
 * above the chip background. The atoms take no input, so the chip's tap and the caret still belong to
 * the field. Positions come from the current layout and are checked against the drawn text so a stale
 * layout while typing or syncing just skips an atom for a frame.
 */
@Composable
internal fun MentionAtoms(plan: BlockPlan, replica: Replica, layout: TextLayoutResult?, base: Int) {
    if (layout == null) return
    val density = LocalDensity.current
    for (target in plan.targets) {
        val atom = when (target.kind) {
            ChipTargetKind.Member -> replica.members[target.value]?.let { MentionAtom.MemberAtom(it) }
            ChipTargetKind.Project -> replica.projects[target.value]?.let { MentionAtom.ProjectAtom(it) }
            ChipTargetKind.Issue, ChipTargetKind.Url, ChipTargetKind.Code -> null
        } ?: continue
        val sizePx = with(density) { atom.size.toPx() }
        val at = atomOffset(layout, base + target.start, base + target.end, atom.label, sizePx) ?: continue
        Box(Modifier.offset { at }.clearAndSetSemantics {}) {
            when (atom) {
                is MentionAtom.MemberAtom -> ZkAvatar(atom.member, size = atom.size)
                is MentionAtom.ProjectAtom -> ZkProjectIcon(atom.project, tint = Zk.colors.t2, size = atom.size)
            }
        }
    }
}

/** Where an atom of [sizePx] goes, centred in the leading slot of a chip whose drawn label is [label]. */
private fun atomOffset(layout: TextLayoutResult, start: Int, end: Int, label: String, sizePx: Float): IntOffset? {
    val text = layout.layoutInput.text
    if (start < 0 || end > text.length || end - start != label.length) return null
    if (!matchesAt(text, start, label)) return null
    val slotEnd = minOf(start + ATOM_SLOT.length, end)
    if (start >= slotEnd) return null
    val line = layout.getLineForOffset(start)
    var left = Float.MAX_VALUE
    var right = Float.MIN_VALUE
    for (i in start until slotEnd) {
        if (layout.getLineForOffset(i) != line) break
        val box = layout.getBoundingBox(i)
        left = minOf(left, box.left)
        right = maxOf(right, box.right)
    }
    if (left >= right) return null
    val top = layout.getLineTop(line)
    val bottom = layout.getLineBottom(line)
    val x = left + (right - left - sizePx) / 2f
    val y = top + (bottom - top - sizePx) / 2f
    return IntOffset(x.roundToInt(), y.roundToInt())
}

private fun matchesAt(text: CharSequence, start: Int, expected: String): Boolean {
    if (start + expected.length > text.length) return false
    for (i in expected.indices) if (text[start + i] != expected[i]) return false
    return true
}

/** The target a tap at [at] hits, testing each drawn character's box so empty space after it is not a hit. */
private fun chipAt(layout: TextLayoutResult?, targets: List<ChipTarget>, at: Offset): ChipTarget? {
    if (layout == null) return null
    val length = layout.layoutInput.text.length
    for (t in targets) {
        if (t.start < 0 || t.end > length) continue
        for (i in t.start until t.end) {
            val box = layout.getBoundingBox(i)
            if (at.x >= box.left && at.x < box.right && at.y >= box.top && at.y < box.bottom) return t
        }
    }
    return null
}

/** Follows a link, copies a code, or follows a chip only if the replica still knows it: an unknown key or id is not a link. */
internal fun followChip(target: ChipTarget, replica: Replica, links: MarkdownLinks, copyCode: (String) -> Unit) {
    when (target.kind) {
        ChipTargetKind.Issue -> if (replica.issues.containsKey(target.value)) links.onIssue(target.value)
        ChipTargetKind.Member -> if (replica.members[target.value] != null) links.onMember(target.value)
        ChipTargetKind.Project -> if (replica.projects[target.value] != null) links.onProject(target.value)
        ChipTargetKind.Url -> links.onUrl(target.value)
        ChipTargetKind.Code -> copyCode(target.value)
    }
}

/** Hands each picture or video a keyboard or a paste brings to [onPicture]. */
private class PictureReceiver(private val onPicture: (Uri) -> Unit) : ReceiveContentListener {
    override fun onReceive(transferableContent: TransferableContent): TransferableContent? {
        val data = transferableContent.clipEntry.clipData
        var took = false
        for (k in 0 until data.itemCount) {
            val uri = data.getItemAt(k).uri ?: continue
            onPicture(uri)
            took = true
        }
        // Whatever had no address is text: the field takes it itself.
        return if (took) null else transferableContent
    }
}

@Composable
private fun UploadStandIn(name: String) {
    Row(Modifier.fillMaxWidth().background(Zk.colors.wash, RoundedCornerShape(12.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        ZkText("Uploading $name…", style = Zk.type.secondary, color = Zk.colors.t3, maxLines = 1)
    }
}
