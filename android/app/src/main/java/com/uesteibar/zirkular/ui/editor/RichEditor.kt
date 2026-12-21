@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.uesteibar.zirkular.ui.editor

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.contentReceiver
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.files.FileMedia
import com.uesteibar.zirkular.ui.markdown.Checkbox
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.theme.Zk

private val BLOCK_GAP = 10.dp
private val LIST_INDENT = 22.dp
private const val ALT_OF_PICTURE = "!\\[([^\\]\\n]*)\\]"

/**
 * The text of a description or a comment, edited as it is read: the same blocks the reader draws, each with
 * the caret in it. Looks are the reader's, so that a tap changes nothing but where the caret is.
 * [onPicture] gets a picture that was pasted or dropped into a field.
 */
@Composable
fun RichEditor(
    state: EditorState,
    replica: Replica,
    credentials: Credentials?,
    links: MarkdownLinks,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    onPicture: ((Uri) -> Unit)? = null,
    style: TextStyle = Zk.type.body,
) {
    val blocks = state.doc.blocks
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BLOCK_GAP)) {
        blocks.forEachIndexed { i, block ->
            val hint = if (blocks.size == 1) placeholder else null
            Block(state, blocks, i, block, replica, credentials, links, hint, onPicture, style)
            state.uploads.filter { it.afterBlockId == block.id }.forEach { UploadStandIn(it.name) }
        }
    }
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
    placeholder: String?,
    onPicture: ((Uri) -> Unit)?,
    style: TextStyle,
) {
    val c = Zk.colors
    val picture = block.picture()
    val field = @Composable { s: TextStyle, hint: String?, mod: Modifier -> BlockField(state, block, s, r, hint, onPicture, mod) }
    when {
        picture != null -> {
            val alt = Regex(ALT_OF_PICTURE).find(block.text)?.groupValues?.get(1).orEmpty()
            FileMedia(r.files[picture] ?: state.uploaded[picture], alt, creds, links.onPicture)
        }
        block.kind == BlockKind.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(c.line))
        block.kind == BlockKind.Code -> Box(Modifier.fillMaxWidth().background(c.wash, RoundedCornerShape(12.dp)).padding(12.dp)) {
            field(Zk.type.mono.copy(color = c.t1), placeholder, Modifier)
        }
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

/** The position of numbered block [i] in the run of numbered blocks it is part of. */
internal fun numberOf(blocks: List<EditorBlock>, i: Int): Int {
    var n = 1
    var k = i - 1
    while (k >= 0 && blocks[k].kind == BlockKind.Numbered) {
        n++
        k--
    }
    return n
}

@Composable
private fun BlockField(
    editor: EditorState,
    block: EditorBlock,
    style: TextStyle,
    r: Replica,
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
    val output = remember(block.kind, c.isDark) { BlockOutput(block.kind, look) { replica.value } }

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
            .focusRequester(focus)
            .onFocusChanged { editor.focusChanged(block.id, it.isFocused) }
            .then(if (onPicture != null) Modifier.contentReceiver(PictureReceiver(onPicture)) else Modifier),
        textStyle = style.copy(color = if (style.color == androidx.compose.ui.graphics.Color.Unspecified) c.t1 else style.color),
        cursorBrush = SolidColor(c.t1),
        lineLimits = TextFieldLineLimits.MultiLine(),
        inputTransformation = input,
        outputTransformation = output,
        keyboardOptions = KeyboardOptions(
            capitalization = if (block.kind == BlockKind.Code) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
            autoCorrectEnabled = block.kind != BlockKind.Code,
            keyboardType = KeyboardType.Text,
        ),
        decorator = TextFieldDecorator { inner ->
            Box {
                if (placeholder != null && state.text.length <= LEAD.length) {
                    ZkText(placeholder, style = style, color = c.t4)
                }
                inner()
            }
        },
    )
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
