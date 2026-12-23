package com.uesteibar.zirkular.push

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaCache
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.replica.replicaKey

/**
 * The member a push names. Member ids are the same in every workspace, so the replica in memory serves;
 * else what the phone keeps of the push's workspace, which is all a push that starts the app has.
 */
suspend fun authorOf(session: StoredSession?, slug: String?, actorId: String, open: Replica, kept: ReplicaCache): Member? {
    if (session == null) return null
    open.members[actorId]?.let { return it }
    val workspace = if (slug == null) session.workspace else session.workspaces.find { it.slug == slug }
    return workspace?.let { kept.load(session.replicaKey.copy(workspaceId = it.id)) }?.members?.get(actorId)
}
