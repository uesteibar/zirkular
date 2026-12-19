package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.model.IssueStatus

/** What the prompt asks, word for word: the answer is the `note` the server posts as a comment. */
const val WAITING_QUESTION = "What are you waiting for, and from whom?"

/** Whether a change of status is a move into Waiting, the only one that carries a note. */
fun entersWaiting(issue: Issue, to: String?): Boolean =
    to == IssueStatus.Waiting.wire && issue.status != IssueStatus.Waiting.wire
