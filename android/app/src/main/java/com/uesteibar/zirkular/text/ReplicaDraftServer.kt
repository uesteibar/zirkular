package com.uesteibar.zirkular.text

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.api.RecurrencePatch
import com.uesteibar.zirkular.api.UnreachableException
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.replica.LogEvent
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import java.io.IOException

private const val HTTP_NOT_FOUND = 404

/** The last edit of a field by anyone but [me], newest first. */
fun lastOtherEditor(history: List<LogEvent>, part: TextPart, me: String): String? =
    history.lastOrNull { it.actor != me && part.field in it.fields }?.actor

/**
 * The server for [TextDrafts]. A write to the workspace that is open goes through [writes], so that the screens
 * show it at once; one to another workspace goes to the server alone. Both use the credentials given.
 */
class ReplicaDraftServer(
    private val api: ZirkularApi,
    private val replica: ReplicaStore,
    private val writes: ReplicaWrites,
    private val me: () -> String,
) : DraftServer {
    override suspend fun look(to: Credentials, key: DraftKey): Look = try {
        when (key.target) {
            TextTarget.Issue -> {
                val detail = api.issueDetail(to, key.id)
                val text = if (key.part == TextPart.Title) detail.issue.title else detail.issue.description
                Look.Found(text, lastOtherEditor(detail.history, key.part, me()))
            }
            TextTarget.Recurrence -> {
                val template = api.recurrence(to, key.id).recurrence.template
                Look.Found(if (key.part == TextPart.Title) template.title else template.description, null)
            }
        }
    } catch (e: ApiException) {
        if (e.status == HTTP_NOT_FOUND) Look.Gone else Look.Unreachable
    } catch (_: IOException) {
        Look.Unreachable
    }

    override suspend fun write(to: Credentials, key: DraftKey, text: String): WriteResult<*> {
        val title = text.takeIf { key.part == TextPart.Title }
        val description = text.takeIf { key.part == TextPart.Description }
        val open = replica.state.value.key == key.replica
        return when (key.target) {
            TextTarget.Issue -> {
                val patch = IssuePatch(title = title, description = description)
                if (open) writes.updateIssue(key.id, patch, to = to) else direct { api.updateIssue(to, key.id, patch) }
            }
            TextTarget.Recurrence -> {
                val patch = RecurrencePatch(title = title, description = description)
                if (open && key.id in replica.state.value.view.recurrences) {
                    writes.updateRecurrence(key.id, patch, to = to)
                } else {
                    direct { api.updateRecurrence(to, key.id, patch) }
                }
            }
        }
    }

    private suspend fun direct(send: suspend () -> Unit): WriteResult<Unit> = try {
        send()
        WriteResult.Ok(Unit, emptyList())
    } catch (e: ApiException) {
        WriteResult.Refused(e.message ?: "Request failed", offline = false, code = e.code)
    } catch (e: UnreachableException) {
        WriteResult.Refused(e.message ?: "The server can't be reached", offline = true)
    } catch (e: IOException) {
        WriteResult.Refused(e.message ?: "Something went wrong", offline = false)
    }
}
