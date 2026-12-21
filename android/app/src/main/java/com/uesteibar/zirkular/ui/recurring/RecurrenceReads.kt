package com.uesteibar.zirkular.ui.recurring

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Occurrence
import com.uesteibar.zirkular.api.RecurrenceDetail
import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.api.RecurrencePreviewBody
import com.uesteibar.zirkular.api.RecurrenceRead
import com.uesteibar.zirkular.api.ZirkularApi
import java.time.LocalDate

/**
 * What recurring screens read from the server and the replica does not keep: a rule's preview, a recurrence's
 * progress and copies, and the periods to come.
 */
class RecurrenceReads(private val api: ZirkularApi, private val credentials: Credentials) {
    suspend fun preview(body: RecurrencePreviewBody): RecurrencePreview = api.previewRecurrence(credentials, body)

    suspend fun list(projectId: String): List<RecurrenceRead> = api.recurrences(credentials, projectId)

    suspend fun detail(id: String): RecurrenceDetail = api.recurrence(credentials, id)

    suspend fun occurrences(from: LocalDate, to: LocalDate, projectId: String? = null): List<Occurrence> =
        api.occurrences(credentials, from.toString(), to.toString(), projectId)
}
