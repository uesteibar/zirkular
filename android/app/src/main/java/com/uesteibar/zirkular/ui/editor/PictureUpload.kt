package com.uesteibar.zirkular.ui.editor

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.WriteResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The type of a file whose app does not say it. */
const val UNKNOWN_FILE_TYPE = "application/octet-stream"
private const val DEFAULT_NAME = "file"

/** A file the person picked or pasted, read into memory. */
class PickedFile(val name: String, val type: String, val bytes: ByteArray)

suspend fun readPicked(context: Context, uri: Uri): PickedFile? {
    val resolver = context.contentResolver
    return withContext(Dispatchers.IO) {
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment ?: DEFAULT_NAME
        val bytes = runCatching { resolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        bytes?.let { PickedFile(name, resolver.getType(uri) ?: UNKNOWN_FILE_TYPE, it) }
    }
}

/**
 * Uploads what is at [uri] with [send], while a stand-in shows where it will land. A picture or video goes into
 * the text as the web puts it; any other file is only uploaded. [onUploaded] sees the file either way, a refusal
 * goes to [onRefused] and leaves nothing behind.
 */
fun EditorState.upload(
    scope: CoroutineScope,
    context: Context,
    uri: Uri,
    send: suspend (PickedFile) -> WriteResult<IssueFile>,
    onRefused: (String) -> Unit,
    onUploaded: (IssueFile) -> Unit = {},
) {
    scope.launch {
        val picked = readPicked(context, uri) ?: return@launch
        val token = beginUpload(picked.name)
        when (val result = send(picked)) {
            is WriteResult.Ok -> {
                onUploaded(result.value)
                finishUpload(token, result.value)
            }
            is WriteResult.Refused -> {
                onRefused(result.message)
                finishUpload(token, null)
            }
        }
    }
}
