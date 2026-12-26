package com.uesteibar.zirkular.ui.drafts

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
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

@Composable
private fun rememberDraftStore(): DraftStore = (LocalContext.current.applicationContext as ZirkularApp).draftStore

/**
 * The comment bar of [issueKey], with what [owner] left in it. Every change is written as it is made. [scope]
 * outlives the page, so a picture still going up reaches the bar that took it.
 */
@Composable
fun rememberCommentBox(owner: ReplicaKey, issueKey: String, kept: KeptDrafts, scope: CoroutineScope): CommentBox {
    val sent = rememberSentDrafts()
    val store = rememberDraftStore()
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

/** The answers [owner] is writing, as the disk has them. */
@Composable
fun rememberAnswerDrafts(owner: ReplicaKey, kept: KeptDrafts): AnswerDrafts {
    val store = rememberDraftStore()
    return remember(owner, kept) { kept.answers(owner, store) }
}

/** The New issue form of one [opening] of the sheet, with [owner]'s draft in it. Every change is written. */
@Composable
fun rememberNewIssueForm(opening: Any, owner: ReplicaKey, scope: CoroutineScope, opened: () -> NewIssueOpening): NewIssueForm {
    val sent = rememberSentDrafts()
    val store = rememberDraftStore()
    fun build() = NewIssueForm(scope, sent, store.slot(owner, NEW_ISSUE_BOX), opened())
    val form = rememberSaveable(
        opening,
        saver = Saver(
            save = { it.save().orEmpty() },
            restore = { saved -> build().apply { restore(saved.ifEmpty { null }) } },
        ),
    ) { build() }
    LaunchedEffect(form) { form.keepWhileChanging() }
    return form
}

/** Offers the Undo of what [form] has just thrown away, on the toast. */
@Composable
fun rememberDiscard(owner: ReplicaKey, drafts: KeptDrafts, delete: (List<String>) -> Unit): (SavedNewIssue) -> DiscardOffer {
    val store = rememberDraftStore()
    return { gone ->
        DiscardOffer(owner, gone, store.slot(owner, NEW_ISSUE_BOX), { drafts.openNewIssue(owner) }, delete)
            .also { drafts.discard = it }
    }
}
