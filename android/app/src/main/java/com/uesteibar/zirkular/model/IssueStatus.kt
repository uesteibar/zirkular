package com.uesteibar.zirkular.model

/** An issue's status, in the web's order, with its wire name. */
enum class IssueStatus(val wire: String, val label: String) {
    Backlog("backlog", "Backlog"),
    Todo("todo", "Todo"),
    InProgress("in_progress", "In progress"),
    Waiting("waiting", "Waiting"),
    InReview("in_review", "In review"),
    Done("done", "Done"),
    Canceled("canceled", "Canceled"),
}
