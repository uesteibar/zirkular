package com.uesteibar.zirkular.ui.issue

import androidx.compose.runtime.Immutable
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.replica.IssueFile
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks

/** Where the page sends a tap. The page knows no routes: the shell turns these into navigation. */
@Immutable
class IssueNav(
    val member: (String) -> Unit,
    val project: (String) -> Unit,
    val issue: (String) -> Unit,
    val request: (String) -> Unit,
    val url: (String) -> Unit,
    val picture: (IssueFile) -> Unit,
) {
    val links = MarkdownLinks(member, project, issue, url, picture)
}

/** What every part of the page reads: the replica, who is reading, the clock, and whether writes may go. */
@Immutable
class IssueContext(
    val key: String,
    val r: Replica,
    val me: String,
    val now: Long,
    val credentials: Credentials?,
    /** Null when writes may go; otherwise the reason they may not. */
    val refused: String?,
    val nav: IssueNav,
    /** Files uploaded for a comment that is not sent yet: the comment bar shows them, the issue's list does not. */
    val held: Set<String> = emptySet(),
) {
    val canWrite: Boolean get() = refused == null
    val iAmHuman: Boolean get() = r.members[me]?.isAgent == false

    fun name(id: String?): String = id?.let { r.members[it]?.short } ?: "someone"
}
