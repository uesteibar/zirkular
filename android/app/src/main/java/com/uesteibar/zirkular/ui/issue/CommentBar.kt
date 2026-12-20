package com.uesteibar.zirkular.ui.issue

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.theme.zkFloating
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk

private const val COMMENT_PLACEHOLDER = "Add comment…"
private const val COMMENT_LINES_MAX = 6

/** Who a comment in the bar answers. */
data class ReplyTarget(val commentId: String, val authorId: String, val author: String)

/**
 * Linear's floating comment bar: an attach button, a wide pill for the text and a send button.
 * It is a plain Markdown text field until the rich editor of ZIR-86 takes its place.
 */
@Composable
fun CommentBar(
    text: String,
    onText: (String) -> Unit,
    reply: ReplyTarget?,
    onClearReply: () -> Unit,
    canWrite: Boolean,
    sending: Boolean,
    onAttach: () -> Unit,
    onSend: () -> Unit,
    focus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ZkIconButton(ZkIcons.Paperclip, "Attach file", onAttach, enabled = canWrite)
        Column(
            Modifier
                .weight(1f)
                .zkFloating(RoundedCornerShape(24.dp))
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
            PlainTextArea(text, onText, COMMENT_PLACEHOLDER, Modifier.fillMaxWidth(), enabled = canWrite, maxLines = COMMENT_LINES_MAX, focusRequester = focus)
        }
        ZkIconButton(
            ZkIcons.ArrowUp,
            "Send comment",
            onSend,
            look = if (text.isNotBlank()) ZkButtonLook.Filled else ZkButtonLook.Floating,
            enabled = canWrite && !sending && text.isNotBlank(),
        )
    }
}
