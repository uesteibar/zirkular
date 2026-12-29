package com.uesteibar.zirkular.ui.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.editor.BlockKind
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.RichEditor
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.issue.UploadChips
import com.uesteibar.zirkular.ui.markdown.Markdown
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

/** An answer's editor follows no chip or link: a tap there places the caret. A picture opens larger. */
private fun fieldLinks(pictures: FieldPictures?) = MarkdownLinks({}, {}, {}, {}, { pictures?.open?.invoke(it) }, {})

/** The Markdown of what is written, or nothing: an emptied list would otherwise go as its bare marker. */
fun writtenMarkdown(editor: EditorState): String =
    if (editor.doc.blocks.any { it.table != null || (it.kind != BlockKind.Rule && it.text.isNotBlank()) }) editor.sentMarkdown else ""

/**
 * An answer, or an epic's description, written in the app's editor, inside the box of a field: Markdown in, Markdown
 * out, with no `@` list. It takes pictures only with [pictures], from a paperclip in its corner. [id] names the
 * field: its editor, with its own undo, lives as long as it does. A [value] from elsewhere (Undo, an answer that did
 * not go) replaces what the editor shows. While it is not [enabled], the text reads as it will be sent. [onWriting]
 * gets the editor while it has the caret, for the page's bar above the keyboard. [focusOnOpen] puts the caret at the
 * end of the text when the field appears.
 */
@Composable
internal fun AnswerEditorField(
    id: String,
    value: String,
    onChange: (String) -> Unit,
    onWriting: (EditorState?) -> Unit,
    placeholder: String,
    enabled: Boolean,
    minHeight: Dp,
    replica: Replica,
    credentials: Credentials?,
    focusOnOpen: Boolean = false,
    pictures: FieldPictures? = null,
) {
    val c = Zk.colors
    val editor = rememberFieldEditor(id, value, onChange)
    LaunchedEffect(editor) { if (focusOnOpen) editor.focusEnd() }
    pictures?.let { TakesPictures(editor, it) }
    TellsWriting(editor, onWriting)
    val shape = RoundedCornerShape(16.dp)
    val style = Zk.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = c.t1)
    val links = remember(pictures) { fieldLinks(pictures) }
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .clip(shape)
            .background(c.wash)
            .border(1.dp, c.line, shape)
            .then(if (enabled) Modifier.clickable(remember { MutableInteractionSource() }, null, onClick = editor::focusEnd) else Modifier),
    ) {
        Column(Modifier.padding(start = 14.dp, top = 13.dp, end = if (pictures == null) 14.dp else ZkDimens.control, bottom = 13.dp)) {
            pictures?.let { UploadChips(it.uploads) }
            if (enabled) {
                RichEditor(
                    editor, replica, credentials, links,
                    followLinks = false, placeholder = placeholder, onPicture = pictures?.paste, style = style,
                )
            } else {
                ReadOnlyText(value, placeholder, replica, credentials, links, style)
            }
        }
        pictures?.let {
            ZkIconButton(
                ZkIcons.Paperclip, "Attach picture", it.pick, Modifier.align(Alignment.BottomEnd),
                look = ZkButtonLook.Plain, enabled = enabled, tint = c.t3,
            )
        }
    }
}

/** The editor of the field [id]. It tells [onChange] what is written, and takes in a [value] from elsewhere. */
@Composable
private fun rememberFieldEditor(id: String, value: String, onChange: (String) -> Unit): EditorState {
    val scope = rememberCoroutineScope()
    val editor = remember(id) { EditorState(value, scope, mentions = false) }
    val shown = remember(id) { arrayOf(value) }
    SideEffect {
        editor.onChange = {
            shown[0] = writtenMarkdown(editor)
            onChange(shown[0])
        }
    }
    LaunchedEffect(editor, value) {
        if (value == shown[0]) return@LaunchedEffect
        shown[0] = value
        editor.load(value)
    }
    return editor
}

/** What is written, as it will be sent. */
@Composable
private fun ReadOnlyText(value: String, placeholder: String, replica: Replica, credentials: Credentials?, links: MarkdownLinks, style: TextStyle) {
    if (value.isEmpty()) ZkText(placeholder, style = style, color = Zk.colors.t4, maxLines = 3) else Markdown(value, replica, credentials, links, style = style)
}

/** [onWriting] gets the editor while it has the caret. */
@Composable
private fun TellsWriting(editor: EditorState, onWriting: (EditorState?) -> Unit) {
    val writing = editor.isFocused
    DisposableEffect(editor, writing) {
        if (writing) onWriting(editor)
        onDispose { if (writing) onWriting(null) }
    }
}

/** The field is where the pictures asked for in it go, for as long as it is on screen. */
@Composable
private fun TakesPictures(editor: EditorState, pictures: FieldPictures) = DisposableEffect(editor) {
    val gone = pictures.shownIn(editor)
    onDispose(gone)
}
