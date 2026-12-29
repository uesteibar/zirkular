package com.uesteibar.zirkular.ui.inbox

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.CONNECTING_WRITE_REASON
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.mediaKind
import com.uesteibar.zirkular.ui.components.OnKeyboardClosed
import com.uesteibar.zirkular.ui.drafts.AnswerDrafts
import com.uesteibar.zirkular.ui.drafts.AttachingFile
import com.uesteibar.zirkular.ui.drafts.attach
import com.uesteibar.zirkular.ui.editor.EditorBar
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.editor.PickedFile
import com.uesteibar.zirkular.ui.editor.UNKNOWN_FILE_TYPE
import com.uesteibar.zirkular.ui.editor.readPicked
import com.uesteibar.zirkular.ui.pickers.Toaster
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

private const val ANY_TYPE = "*/*"
private val PICTURE_TYPES = arrayOf("image/*", "video/*")
private const val UNREADABLE = "Could not read that file"

/** What is said of a file that is no picture or video, as on the web. */
internal fun notShown(name: String) = "$name was not added. An answer takes only pictures and videos the app can show"

private fun tooLate(name: String) = "$name was not added. The request is closed"

/** One field of an answer: the free-text block [block] of a request, or the person's own words when it is null. */
data class AnswerField(val request: String, val issueKey: String, val block: String?) : java.io.Serializable

/**
 * The pictures of one field: [uploads] are on their way, [pick] asks for some, [paste] takes one, [open] shows one
 * larger. [shownIn] names the editor on screen, until what it returns is called.
 */
class FieldPictures(
    val uploads: List<AttachingFile>,
    val pick: () -> Unit,
    val paste: (Uri) -> Unit,
    val open: (IssueFile) -> Unit,
    val shownIn: (EditorState) -> (() -> Unit),
)

/** The field of an answer that has the caret: its [editor], and [pick], its paperclip. */
class AnswerWriting(val editor: EditorState, val pick: () -> Unit)

/**
 * The comment box's bar above the keyboard, for the field of an answer that has the caret. Its picture button is the
 * field's paperclip. Closing the keyboard ends the writing, and the bar goes with it.
 */
@Composable
internal fun AnswerBar(writing: AnswerWriting?, replica: Replica, canWrite: Boolean, toaster: Toaster) {
    val focus = LocalFocusManager.current
    OnKeyboardClosed(Unit) { if (writing != null) focus.clearFocus() }
    EditorBar(writing?.editor.takeIf { canWrite }, replica, onPicture = writing?.pick, toaster = toaster)
}

/**
 * Puts pictures into the answers of [drafts]. They go up in [scope], which outlives the page, so one still on its way
 * reaches its answer though the page is gone. Each is a file of the issue from then on, whatever becomes of the answer.
 */
class AnswerPictures(
    private val drafts: AnswerDrafts,
    private val scope: CoroutineScope,
    private val send: suspend (issueKey: String, PickedFile) -> WriteResult<IssueFile>,
    private val remove: suspend (id: String) -> Unit,
    private val say: (String) -> Unit,
) {
    /**
     * Each of [files] reads one that was picked or pasted. One waits for all the earlier ones of its field before it is
     * read: they stay in order, also when one between them is cancelled, and only one at a time is in memory.
     */
    fun add(field: AnswerField, files: List<suspend () -> PickedFile?>) {
        val editor = drafts.editorOf(field)
        var last: Long? = null
        files.forEach { read ->
            val earlier = drafts.uploads.filter { it.field == field }.map { it.job }
            val file = AttachingFile(field)
            drafts.uploads.attach(file, scope) {
                earlier.joinAll()
                val picked = read()
                file.name = picked?.name
                if (picked == null) say(UNREADABLE) else last = addOne(field, picked, editor, last) ?: last
            }
        }
    }

    /** Returns the block of [editor] the picture is in, when it went into it. */
    private suspend fun addOne(field: AnswerField, picked: PickedFile, editor: EditorState?, after: Long?): Long? {
        if (!picked.isShown()) {
            say(notShown(picked.name))
            return null
        }
        val token = editor?.beginUpload(picked.name, after)
        var here: IssueFile? = null
        var block: Long? = null
        try {
            val file = upload(field, picked)
            if (editor != null && drafts.editorOf(field) === editor) here = file else file?.let { drafts.append(field, it) }
        } finally {
            // Also when it was cancelled.
            if (token != null) block = editor.finishUpload(token, here)
        }
        return block
    }

    /** The file once it is on the issue, or null after saying why the answer does not take it. */
    private suspend fun upload(field: AnswerField, picked: PickedFile): IssueFile? {
        val file = when (val sent = send(field.issueKey, picked)) {
            is WriteResult.Ok -> sent.value
            is WriteResult.Refused -> {
                say(sent.message)
                return null
            }
        }
        if (mediaKind(file) == null) {
            // The server says by its bytes that it is something else.
            say(notShown(file.name))
            remove(file.id)
            return null
        }
        if (drafts[field.request] != null) return file
        say(tooLate(file.name))
        return null
    }
}

/** Whether the app shows it in the text, as far as the phone knows: the server decides by the bytes. */
private fun PickedFile.isShown() = mediaKind(type.takeUnless { it == UNKNOWN_FILE_TYPE }.orEmpty(), name) != null

/** The comment bar's picker, asking for pictures and videos only. */
private class PickPictures : ActivityResultContracts.GetMultipleContents() {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_MIME_TYPES, PICTURE_TYPES)
}

/**
 * How the fields of a request page take pictures: a request and one of its blocks, or null for its own words. The
 * picker can outlive the app: what was picked still goes into the field it was asked for.
 */
@Composable
internal fun rememberAnswerPictures(
    drafts: AnswerDrafts,
    replica: ReplicaStore,
    owner: ReplicaKey?,
    writes: ReplicaWrites,
    writeScope: CoroutineScope,
    onToast: (String) -> Unit,
): PicturesOf {
    val context = LocalContext.current
    val say by rememberUpdatedState(onToast)
    val pictures = remember(drafts, writes, owner) {
        // They stay the workspace's own after a switch.
        val pinned = writes.here()
        AnswerPictures(
            drafts,
            writeScope,
            send = { issue, file ->
                // The app may just have come back from the picker, and be connecting.
                replica.state.first { it.key != null && it.writeRefusedReason != CONNECTING_WRITE_REASON }
                pinned.uploadFile(issue, file.name, file.type, file.bytes)
            },
            remove = { pinned.removeFile(it) },
            say = { say(it) },
        )
    }
    var picking by rememberSaveable { mutableStateOf<AnswerField?>(null) }
    val picker = rememberLauncherForActivityResult(remember { PickPictures() }) { uris ->
        picking?.let { field -> pictures.add(field, uris.map { { readPicked(context, it) } }) }
    }
    return { request, block, open ->
        val field = AnswerField(request.id, request.issueKey, block)
        FieldPictures(
            uploads = drafts.uploads.filter { it.field == field },
            pick = {
                drafts.start(request)
                picking = field
                picker.launch(ANY_TYPE)
            },
            paste = { uri ->
                drafts.start(request)
                pictures.add(field, listOf { readPicked(context, uri) })
            },
            open = open,
            shownIn = { editor -> drafts.shows(field, editor) },
        )
    }
}
