package com.uesteibar.zirkular.ui.recurring

/** A project's Recurring list, reached from the project's `…` menu. */
const val RECURRING_LIST_ROUTE = "project/{id}/recurring"

/** One recurring issue's page. */
const val RECURRING_ROUTE = "project/{id}/recurring/{recurrenceId}"

fun recurringListRoute(projectId: String) = "project/$projectId/recurring"

fun recurringRoute(projectId: String, id: String) = "project/$projectId/recurring/$id"
