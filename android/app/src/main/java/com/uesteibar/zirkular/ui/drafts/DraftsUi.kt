package com.uesteibar.zirkular.ui.drafts

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.uesteibar.zirkular.ui.newissue.NewIssueDraft
import kotlinx.coroutines.CoroutineScope

private const val SENT_PREFS = "sent_drafts"
private const val SENT_IDS = "ids"

@Composable
fun rememberSentDrafts(): SentDrafts {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        val prefs = context.getSharedPreferences(SENT_PREFS, Context.MODE_PRIVATE)
        SentDrafts(
            read = { prefs.getStringSet(SENT_IDS, emptySet()).orEmpty() },
            write = { prefs.edit().putStringSet(SENT_IDS, it).apply() },
        )
    }
}

/**
 * The comment bar of the page on screen. [key] names its workspace and issue. [scope] outlives the page, so a
 * picture still going up reaches the bar that took it.
 */
@Composable
fun rememberCommentBox(key: String, kept: KeptDrafts, scope: CoroutineScope): CommentBox {
    val sent = rememberSentDrafts()
    fun box() = kept.sendingComments[key] ?: CommentBox(scope, sent)
    val box = rememberSaveable(
        key,
        saver = Saver(save = { it.save().orEmpty() }, restore = { saved -> box().apply { if (!sending) restore(saved.ifEmpty { null }) } }),
    ) { box() }
    DisposableEffect(box) {
        box.left = false
        onDispose { box.left = true }
    }
    // A comment that failed after its page was left is put back when the issue opens again.
    val waiting = key in kept.unsentComments
    LaunchedEffect(box, waiting) {
        if (waiting) kept.unsentComments.take(key)?.let(box::putBack)
    }
    return box
}

/** The New issue form of one opening, told apart by [opening]; [start] is read once. */
@Composable
fun rememberNewIssueForm(opening: Any, scope: CoroutineScope, start: () -> NewIssueDraft): NewIssueForm {
    val sent = rememberSentDrafts()
    return rememberSaveable(
        opening,
        saver = Saver(
            save = { it.save().orEmpty() },
            restore = { saved -> NewIssueForm(scope, sent, start()).apply { restore(saved.ifEmpty { null }) } },
        ),
    ) { NewIssueForm(scope, sent, start()) }
}
