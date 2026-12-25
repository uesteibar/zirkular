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
import com.uesteibar.zirkular.ZirkularApp
import com.uesteibar.zirkular.replica.ReplicaKey
import kotlinx.coroutines.CoroutineScope

private const val SENT_PREFS = "sent_drafts"
private const val SENT_IDS = "sent"

@Composable
fun rememberSentDrafts(): SentDrafts {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        val prefs = context.getSharedPreferences(SENT_PREFS, Context.MODE_PRIVATE)
        SentDrafts(
            read = { prefs.getString(SENT_IDS, null).orEmpty() },
            write = { prefs.edit().putString(SENT_IDS, it).apply() },
        )
    }
}

/**
 * The comment bar of the page on screen. [key] names its workspace and issue. [scope] outlives the page, so a
 * picture still going up reaches the bar that took it.
 */
/** The bar of [issueKey], with what [owner] left in it. Every change is written as it is made. */
@Composable
fun rememberCommentBox(owner: ReplicaKey, issueKey: String, kept: KeptDrafts, scope: CoroutineScope): CommentBox {
    val sent = rememberSentDrafts()
    val store = (LocalContext.current.applicationContext as ZirkularApp).draftStore
    val box = remember(owner, issueKey) {
        kept.sendingComments[owner to issueKey] ?: CommentBox(scope, sent, store.slot(owner, issueKey))
    }
    LaunchedEffect(box) { box.keepWhileChanging() }
    DisposableEffect(box) {
        box.left = false
        onDispose { box.left = true }
    }
    return box
}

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
