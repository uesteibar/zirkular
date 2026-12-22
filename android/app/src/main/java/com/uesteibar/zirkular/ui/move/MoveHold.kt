package com.uesteibar.zirkular.ui.move

import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.subIssues
import com.uesteibar.zirkular.ui.lists.activeClaim

/**
 * Why the issue cannot move now, or null: someone has claimed it, or a sub-issue that would move along
 * (law 37). The server refuses the same way; this says so before anyone asks.
 */
fun moveHold(r: Replica, key: String, nowMs: Long): String? =
    (listOf(key) + subIssues(r, key)).firstNotNullOfOrNull { k ->
        val claim = r.issues[k]?.let { activeClaim(it, nowMs) } ?: return@firstNotNullOfOrNull null
        "${r.members[claim.member]?.name ?: "Someone"} is working on ${if (k == key) "it" else k}"
    }
