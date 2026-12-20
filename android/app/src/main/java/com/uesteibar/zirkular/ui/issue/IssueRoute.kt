package com.uesteibar.zirkular.ui.issue

/** The route of the issue page, `issue/{key}`. */
const val ISSUE_ROUTE_PATTERN = "issue/{key}"

fun issueRoute(key: String): String = "issue/$key"

/** The host of a `zirkular://issue/KEY` link that opens the page. */
const val ISSUE_LINK_HOST = "issue"
