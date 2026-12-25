package com.uesteibar.zirkular.ui.issue

import kotlinx.serialization.Serializable
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.toastsStayAbove
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.RichEditor
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.theme.zkFloating
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk

private const val COMMENT_PLACEHOLDER = "Add comment…"
private val COMMENT_MAX_HEIGHT = 144.dp

/** Who a comment in the bar answers. */
@Serializable
data class ReplyTarget(val commentId: String, val authorId: String, val author: String)

/**
 * Linear's floating comment bar: an attach button, a wide pill for the text and a send button.
 * The text is the rich editor, so a comment is written the way it is read.
 */
@Composable
fun CommentBar(
    editor: EditorState,
    replica: Replica,
    credentials: Credentials?,
    links: MarkdownLinks,
    onPicture: (Uri) -> Unit,
    reply: ReplyTarget?,
    onClearReply: () -> Unit,
    canWrite: Boolean,
    onAttach: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).toastsStayAbove(),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ZkIconButton(ZkIcons.Paperclip, "Attach file", onAttach, enabled = canWrite)
        Column(
            Modifier
                .weight(1f)
                .zkFloating(RoundedCornerShape(24.dp))
                .clickable(remember { MutableInteractionSource() }, null, onClick = editor::focusEnd)
                .heightIn(min = 44.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            if (reply != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ZkText("Replying to ${reply.author}", Modifier.weight(1f), style = Zk.type.secondary, color = c.t3)
                    Box(Modifier.padding(start = 8.dp)) {
                        ZkIconButton(ZkIcons.X, "Cancel reply", onClearReply, look = ZkButtonLook.Plain, size = 28.dp, iconSize = 14.dp)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().heightIn(max = COMMENT_MAX_HEIGHT).verticalScroll(rememberScrollState())) {
                RichEditor(editor, replica, credentials, links, placeholder = COMMENT_PLACEHOLDER, onPicture = onPicture)
            }
        }
        ZkIconButton(
            ZkIcons.ArrowUp,
            "Send comment",
            onSend,
            look = if (!editor.isEmpty) ZkButtonLook.Filled else ZkButtonLook.Floating,
            enabled = canWrite && !editor.isEmpty && !editor.isUploading,
        )
    }
}
