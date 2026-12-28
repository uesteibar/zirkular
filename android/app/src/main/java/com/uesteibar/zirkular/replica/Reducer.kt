package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.model.IssueStatus
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/*
 * The web's reducer (web/src/replica/reducer.ts), case by case: the same events give the same state.
 * What differs is said where it differs: comments are kept, and an event that lacks a field it must
 * have throws [IllegalArgumentException] instead of writing a row with holes.
 */

/** The event kinds this build reduces. The names are the server's (src/events.rs). */
object Kind {
    const val MEMBER_JOINED = "member.joined"
    const val MEMBER_UPDATED = "member.updated"
    const val MEMBER_REVOKED = "member.revoked"
    const val PROJECT_CREATED = "project.created"
    const val PROJECT_UPDATED = "project.updated"
    const val PROJECT_DELETED = "project.deleted"
    const val PROJECT_RESTORED = "project.restored"
    const val PROJECT_TRANSFERRED = "project.transferred"
    const val PROJECT_AGENT_INVITED = "project.agent_invited"
    const val PROJECT_AGENT_REMOVED = "project.agent_removed"
    const val PROJECT_AGENT_ACCESS = "project.agent_access"
    const val EPIC_CREATED = "epic.created"
    const val EPIC_UPDATED = "epic.updated"
    const val EPIC_DELETED = "epic.deleted"
    const val EPIC_RESTORED = "epic.restored"
    const val VIEW_CREATED = "view.created"
    const val VIEW_UPDATED = "view.updated"
    const val VIEW_DELETED = "view.deleted"
    const val VIEW_RESTORED = "view.restored"
    const val LABEL_CREATED = "label.created"
    const val ISSUE_CREATED = "issue.created"
    const val ISSUE_UPDATED = "issue.updated"
    const val ISSUE_RANKED = "issue.ranked"
    const val ISSUE_PAUSED = "issue.paused"
    const val ISSUE_RESUMED = "issue.resumed"
    const val ISSUE_DELETED = "issue.deleted"
    const val ISSUE_RESTORED = "issue.restored"
    const val ISSUE_MOVED = "issue.moved"
    const val ISSUE_LINKED = "issue.linked"
    const val ISSUE_UNLINKED = "issue.unlinked"
    const val ISSUE_CLAIMED = "issue.claimed"
    const val ISSUE_RELEASED = "issue.released"
    const val COMMENT_CREATED = "comment.created"
    const val FILE_ADDED = "file.added"
    const val FILE_REMOVED = "file.removed"
    const val FILE_RESTORED = "file.restored"
    const val REQUEST_CREATED = "request.created"
    const val REQUEST_ANSWERED = "request.answered"
    const val REQUEST_RESOLVED = "request.resolved"
    const val REQUEST_REOPENED = "request.reopened"

    /** A member's own Inbox marks: only their stream carries it, and the replica keeps nothing of it. */
    const val INBOX_MARKED = "inbox.marked"

    /** The person's own notification settings changed: private to their stream, and the replica keeps nothing of it. */
    const val NOTIFICATIONS_UPDATED = "notifications.updated"

    /**
     * A run of text saves has ended: a signal for agents. The stream carries it to people too, and the
     * replica keeps nothing of it: each save already came as `issue.updated`.
     */
    const val ISSUE_TEXT_SETTLED = "issue.text_settled"

    const val RECURRENCE_CREATED = "recurrence.created"
    const val RECURRENCE_UPDATED = "recurrence.updated"
    const val RECURRENCE_DELETED = "recurrence.deleted"
    const val RECURRENCE_RESTORED = "recurrence.restored"

    const val WORKSPACE_CREATED = "workspace.created"
    const val WORKSPACE_UPDATED = "workspace.updated"
    const val WORKSPACE_MEMBER_ADDED = "workspace.member_added"
    const val WORKSPACE_MEMBER_REMOVED = "workspace.member_removed"
    const val WORKSPACE_ROLE_CHANGED = "workspace.role_changed"
    const val WORKSPACE_DELETED = "workspace.deleted"
    const val WORKSPACE_RESTORED = "workspace.restored"

    /** The kinds about a workspace itself. Their payload names it by `id`. */
    val OF_WORKSPACE: Set<String> = setOf(
        WORKSPACE_CREATED, WORKSPACE_UPDATED, WORKSPACE_MEMBER_ADDED, WORKSPACE_MEMBER_REMOVED,
        WORKSPACE_ROLE_CHANGED, WORKSPACE_DELETED, WORKSPACE_RESTORED,
    )

    val KNOWN: Set<String> = OF_WORKSPACE + setOf(
        MEMBER_JOINED, MEMBER_UPDATED, MEMBER_REVOKED,
        PROJECT_CREATED, PROJECT_UPDATED, PROJECT_DELETED, PROJECT_RESTORED, PROJECT_TRANSFERRED,
        PROJECT_AGENT_INVITED, PROJECT_AGENT_REMOVED, PROJECT_AGENT_ACCESS,
        EPIC_CREATED, EPIC_UPDATED, EPIC_DELETED, EPIC_RESTORED,
        VIEW_CREATED, VIEW_UPDATED, VIEW_DELETED, VIEW_RESTORED,
        LABEL_CREATED,
        ISSUE_CREATED, ISSUE_UPDATED, ISSUE_RANKED, ISSUE_PAUSED, ISSUE_RESUMED, ISSUE_DELETED, ISSUE_RESTORED, ISSUE_MOVED,
        ISSUE_LINKED, ISSUE_UNLINKED, ISSUE_CLAIMED, ISSUE_RELEASED,
        COMMENT_CREATED,
        FILE_ADDED, FILE_REMOVED, FILE_RESTORED,
        REQUEST_CREATED, REQUEST_ANSWERED, REQUEST_RESOLVED, REQUEST_REOPENED,
        INBOX_MARKED, NOTIFICATIONS_UPDATED, ISSUE_TEXT_SETTLED,
        RECURRENCE_CREATED, RECURRENCE_UPDATED, RECURRENCE_DELETED, RECURRENCE_RESTORED,
    )
}

/** Events a local (not yet confirmed) change uses. They carry no seq of the log. */
const val LOCAL_SEQ = 0L

fun fromSnapshot(s: Snapshot): Replica = Replica(
    seq = s.seq,
    members = s.members.associateBy { it.id },
    projects = s.projects.associateBy { it.id },
    epics = s.epics.associateBy { it.id },
    labels = s.workspaceLabels?.map { it.name }?.distinct() ?: s.labels,
    issues = s.issues.associateBy { it.key },
    requests = s.requests.associateBy { it.id },
    links = s.links,
    mentions = s.mentions,
    files = s.files.associate { it.id to toFile(it) },
    comments = s.comments.groupBy { it.issueKey }.mapValues { (_, list) -> list.sortedBy { it.at } },
    recurrences = s.recurrences.associateBy { it.id },
    views = s.views.associateBy { it.id },
)

fun applyEvents(state: Replica, events: List<LogEvent>): Replica = events.fold(state, ::applyEvent)

/** Whether this build knows how to reduce the event. An unknown one is skipped, so a cache past it would lose it. */
fun isKnownKind(kind: String): Boolean = kind in Kind.KNOWN

/** One event, applied once: an event the replica already holds changes nothing. */
fun applyEvent(state: Replica, e: LogEvent): Replica {
    if (e.seq != LOCAL_SEQ && e.seq <= state.seq) return state
    val next = reduce(state, e)
    return if (e.seq > next.seq) next.copy(seq = e.seq) else next
}

private fun reduce(s: Replica, e: LogEvent): Replica {
    val p = e.fields
    return when (e.kind) {
        Kind.MEMBER_JOINED -> {
            val member = ZkJson.decodeFromJsonElement(Member.serializer(), p).copy(createdAt = e.at, revokedAt = null)
            s.copy(members = s.members + (member.id to member))
        }
        Kind.MEMBER_UPDATED -> {
            val m = s.members[p.text("id")] ?: return s
            var next = m
            p.obj("name")?.let { next = next.copy(name = it.text(TO) ?: next.name) }
            p.obj("short")?.let { next = next.copy(short = it.text(TO) ?: next.short) }
            p.obj("avatar")?.let { next = next.copy(avatar = it.text(TO) ?: next.avatar) }
            p.obj("avatar_image")?.let { next = next.copy(avatarImage = it.text(TO).orNullIfEmpty()) }
            p.obj("connected_by")?.let { next = next.copy(connectedBy = it.text(TO).orNullIfEmpty()) }
            s.copy(members = s.members + (m.id to next))
        }
        Kind.MEMBER_REVOKED -> {
            val m = s.members[p.text("id")] ?: return s
            s.copy(members = s.members + (m.id to m.copy(revokedAt = e.at)))
        }
        Kind.WORKSPACE_MEMBER_ADDED, Kind.WORKSPACE_MEMBER_REMOVED -> {
            val m = s.members[p.text("member")] ?: return s
            val left = if (e.kind == Kind.WORKSPACE_MEMBER_REMOVED) e.at else null
            s.copy(members = s.members + (m.id to m.copy(revokedAt = left)))
        }
        Kind.PROJECT_CREATED -> {
            val owner = p.text("owner_id").orNullIfEmpty()
            val project = Project(
                id = p.need("id"),
                key = p.need("key"),
                name = p.need("name"),
                nextNumber = 1,
                createdAt = e.at,
                ownerId = owner,
                agentAccess = if (owner != null) AgentAccess.SELECTED else AgentAccess.ALL,
            )
            s.copy(projects = s.projects + (project.id to project))
        }
        Kind.PROJECT_UPDATED -> {
            val pr = s.projects[p.text("id")] ?: return s
            val key = p.obj("key")
            val name = p.obj("name")
            val icon = p.obj("icon")
            if (key == null && name == null && icon == null) return s
            val nextIcon = if (icon != null) icon.text(TO) else pr.icon
            val next = pr.copy(key = key?.text(TO) ?: pr.key, name = name?.text(TO) ?: pr.name, icon = nextIcon.orNullIfEmpty())
            s.copy(projects = s.projects + (pr.id to next))
        }
        // Only the workspace a project leaves reduces this one: where it arrives takes a snapshot (see [route]).
        Kind.PROJECT_DELETED, Kind.PROJECT_TRANSFERRED -> projectDeleted(s, p.text("id"))
        Kind.PROJECT_RESTORED -> {
            val was = ZkJson.decodeFromJsonElement(ProjectRestored.serializer(), p)
            val restored = s.copy(
                projects = s.projects + (was.project.id to was.project),
                epics = s.epics + was.epics.associateBy { it.id },
                views = s.views + was.views.associateBy { it.id },
            )
            was.issues.fold(restored, ::issueRestored)
        }
        Kind.PROJECT_AGENT_INVITED, Kind.PROJECT_AGENT_REMOVED -> {
            val pr = s.projects[p.text("id")] ?: return s
            val member = p.need("member")
            val had = pr.agents.orEmpty()
            val agents = when {
                e.kind == Kind.PROJECT_AGENT_REMOVED -> had - member
                member in had -> had
                else -> had + member
            }
            s.copy(projects = s.projects + (pr.id to pr.copy(agents = agents)))
        }
        Kind.PROJECT_AGENT_ACCESS -> {
            val pr = s.projects[p.text("id")] ?: return s
            val access = p.need("access")
            val agents = if (access == AgentAccess.ALL) null else p.texts("agents").orEmpty()
            s.copy(projects = s.projects + (pr.id to pr.copy(agentAccess = access, agents = agents)))
        }
        Kind.EPIC_CREATED -> {
            val epic = Epic(
                id = p.need("id"),
                projectId = p.need("project_id"),
                name = p.need("name"),
                description = p.text("description").orEmpty(),
                createdAt = e.at,
                archived = false,
            )
            s.copy(epics = s.epics + (epic.id to epic))
        }
        Kind.EPIC_UPDATED -> {
            val ep = s.epics[p.text("id")] ?: return s
            val next = ep.copy(
                name = p.obj("name")?.text(TO) ?: ep.name,
                description = p.obj("description")?.text(TO) ?: ep.description,
                archived = p.bool("archived") ?: ep.archived,
            )
            s.copy(epics = s.epics + (ep.id to next))
        }
        Kind.EPIC_DELETED -> s.copy(epics = s.epics - p.text("id").orEmpty())
        Kind.EPIC_RESTORED -> {
            val epic = Epic(
                id = p.need("id"),
                projectId = p.need("project_id"),
                name = p.need("name"),
                description = p.text("description").orEmpty(),
                createdAt = p.needLong("created_at"),
                archived = p.bool("archived") ?: false,
            )
            s.copy(epics = s.epics + (epic.id to epic))
        }
        Kind.VIEW_CREATED, Kind.VIEW_RESTORED -> {
            val view = ZkJson.decodeFromJsonElement(SavedView.serializer(), p)
            s.copy(views = s.views + (view.id to view))
        }
        Kind.VIEW_UPDATED -> viewUpdated(s, p)
        Kind.VIEW_DELETED -> s.copy(views = s.views - p.need("id"))
        Kind.LABEL_CREATED -> {
            val name = p.need("name")
            if (name in s.labels) s else s.copy(labels = s.labels + name)
        }
        Kind.ISSUE_CREATED -> issueCreated(s, e)
        Kind.RECURRENCE_CREATED -> recurrenceCreated(s, e)
        Kind.RECURRENCE_UPDATED -> recurrenceUpdated(s, e)
        Kind.RECURRENCE_DELETED -> s.copy(recurrences = s.recurrences - p.need("id"))
        Kind.RECURRENCE_RESTORED -> {
            val r = toRecurrence(p)
            s.copy(recurrences = s.recurrences + (r.id to r))
        }
        Kind.ISSUE_RANKED -> {
            val i = s.issues[e.issueKey] ?: return s
            s.copy(issues = s.issues + (i.key to i.copy(rank = p.need("rank"))))
        }
        Kind.ISSUE_DELETED -> issueDeleted(s, e)
        Kind.ISSUE_RESTORED -> {
            val key = e.issueKey ?: return s
            withHistory(issueRestored(s, ZkJson.decodeFromJsonElement(IssueSlice.serializer(), p)), key, e)
        }
        Kind.ISSUE_MOVED -> {
            val key = e.issueKey ?: return s
            withHistory(issueMoved(s, ZkJson.decodeFromJsonElement(IssueSlice.serializer(), p)), key, e)
        }
        Kind.ISSUE_LINKED, Kind.ISSUE_UNLINKED -> onLink(s, e)
        Kind.ISSUE_CLAIMED, Kind.ISSUE_RELEASED -> onClaim(s, e)
        Kind.FILE_ADDED, Kind.FILE_RESTORED, Kind.FILE_REMOVED -> onFile(s, e)
        Kind.ISSUE_UPDATED,
        Kind.COMMENT_CREATED,
        Kind.ISSUE_PAUSED,
        Kind.ISSUE_RESUMED,
        Kind.REQUEST_CREATED,
        Kind.REQUEST_ANSWERED,
        Kind.REQUEST_RESOLVED,
        Kind.REQUEST_REOPENED,
        -> onIssue(s, e)
        else -> s
    }
}

private fun issueCreated(s: Replica, e: LogEvent): Replica {
    val p = e.fields
    val key = e.issueKey ?: return s
    val issue = Issue(
        key = key,
        projectId = p.need("project_id"),
        number = p.needLong("number"),
        epicId = p.text("epic_id"),
        title = p.need("title"),
        description = p.text("description").orEmpty(),
        status = p.need("status"),
        assigneeId = p.text("assignee_id"),
        dueDate = p.text("due_date"),
        dueTime = p.text("due_time"),
        dueTz = p.text("due_tz"),
        dueAt = p.long("due_at"),
        complexity = p.text("complexity"),
        labels = p.texts("labels").orEmpty(),
        pullRequests = emptyList(),
        rank = p.need("rank"),
        creatorId = e.actor,
        createdAt = e.at,
        updatedAt = e.at,
        pausedBy = null,
        pausedAt = null,
        claim = null,
        recurrenceId = p.text("recurrence_id").orNullIfEmpty(),
        occurrenceAt = (p["occurrence_at"] as? JsonPrimitive)?.longOrNull,
    )
    val project = s.projects[issue.projectId]
    val projects = if (project == null) s.projects else s.projects + (project.id to project.copy(nextNumber = maxOf(project.nextNumber, issue.number + 1)))
    val created = s.copy(projects = projects, issues = s.issues + (key to issue))
    return withHistory(created.copy(mentions = describedMentions(created.mentions, e, key, issue.description)), key, e)
}

/** The definition of a recurrence: what an event carries besides it (`from_issue`) is not kept. */
private fun toRecurrence(p: JsonObject): Recurrence = ZkJson.decodeFromJsonElement(Recurrence.serializer(), p)

/** A new recurrence; the issue it was made from, if any, becomes its first copy. */
private fun recurrenceCreated(s: Replica, e: LogEvent): Replica {
    val r = toRecurrence(e.fields)
    val from = e.fields.text("from_issue")?.let { s.issues[it] }
    val issues = if (from == null) s.issues else s.issues + (from.key to from.copy(recurrenceId = r.id))
    return s.copy(issues = issues, recurrences = s.recurrences + (r.id to r))
}

/**
 * Each field of `recurrence.updated` carries `{from, to}`. The template's fields sit beside the
 * definition's by their own names, so the event is laid over both as JSON and read back.
 */
private fun recurrenceUpdated(s: Replica, e: LogEvent): Replica {
    val p = e.fields
    val r = s.recurrences[p.text("id")] ?: return s
    val current = ZkJson.encodeToJsonElement(Recurrence.serializer(), r).jsonObject
    val template = current.getValue("template").jsonObject
    fun JsonObject.changed(fields: List<String>): JsonObject =
        JsonObject(this + fields.mapNotNull { f -> p.obj(f)?.let { f to (it[TO] ?: JsonNull) } })
    val next = JsonObject(current.changed(RECURRENCE_FIELDS) + ("template" to template.changed(TEMPLATE_FIELDS)))
    val updated = toRecurrence(next).copy(updatedAt = e.at)
    return s.copy(recurrences = s.recurrences + (r.id to updated))
}

/** The fields of `recurrence.updated` that sit on the definition itself. */
private val RECURRENCE_FIELDS = listOf("text", "rule", "rule_kind", "sentence", "tz", "starts_at", "paused", "maker_id")

/** The fields of `recurrence.updated` that sit on the template. */
private val TEMPLATE_FIELDS = listOf("title", "description", "labels", "assignee_id", "epic_id", "complexity")

private fun viewUpdated(s: Replica, p: JsonObject): Replica {
    val v = s.views[p.text("id")] ?: return s
    val next = v.copy(
        name = p.obj("name")?.text(TO) ?: v.name,
        filters = p.obj("filters")?.get(TO)?.let { ZkJson.decodeFromJsonElement(VIEW_FILTERS, it) } ?: v.filters,
        display = p.obj("display")?.get(TO)?.let { ZkJson.decodeFromJsonElement(ViewDisplay.serializer(), it) } ?: v.display,
        rank = p.obj("rank")?.text(TO) ?: v.rank,
    )
    return s.copy(views = s.views + (v.id to next))
}

internal val VIEW_FILTERS = ListSerializer(ViewFilter.serializer())

/** The project goes with its epics, views, issues, their requests, their comments and their history. */
private fun projectDeleted(s: Replica, id: String?): Replica {
    if (id == null || id !in s.projects) return s
    val gone = s.issues.values.filter { it.projectId == id }.map { it.key }.toSet()
    return s.copy(
        projects = s.projects - id,
        epics = s.epics.filterValues { it.projectId != id },
        views = s.views.filterValues { it.projectId != id },
        issues = s.issues.filterValues { it.projectId != id },
        requests = s.requests.filterValues { it.issueKey !in gone },
        files = s.files.filterValues { it.issueKey !in gone },
        links = s.links.filter { it.from !in gone && it.to !in gone },
        mentions = s.mentions.filter { it.from !in gone && it.to !in gone },
        history = s.history.filterKeys { it !in gone },
        comments = s.comments.filterKeys { it !in gone },
    )
}

/** The issue, its requests, its comments and its history leave the replica. */
private fun issueDeleted(s: Replica, e: LogEvent): Replica {
    val key = e.issueKey
    if (key == null || key !in s.issues) return s
    return s.copy(
        issues = s.issues - key,
        history = s.history - key,
        comments = s.comments - key,
        requests = s.requests.filterValues { it.issueKey != key },
        links = s.links.filter { it.from != key && it.to != key },
        mentions = s.mentions.filter { it.from != key && it.to != key },
        files = s.files.filterValues { it.issueKey != key },
    )
}

/** What an issue's delete took, as `issue.restored` and `project.restored` carry it back. The rows' own `seq` is not read. */
@Serializable
internal data class IssueSlice(
    val issue: Issue,
    val comments: List<Comment> = emptyList(),
    val requests: List<AgentRequest> = emptyList(),
    val links: List<IssueLink> = emptyList(),
    val mentions: List<Mention> = emptyList(),
    /** Absent on a restore logged before files. */
    val files: List<IssueFile> = emptyList(),
)

@Serializable
internal data class ProjectRestored(
    val id: String,
    val project: Project,
    val epics: List<Epic> = emptyList(),
    val issues: List<IssueSlice> = emptyList(),
    /** Absent on a restore logged before saved views. */
    val views: List<SavedView> = emptyList(),
)

/** The issue comes back with its requests, links, mentions, files and comments. */
private fun issueRestored(s: Replica, slice: IssueSlice): Replica {
    val issue = slice.issue.copy(claim = null)
    val links = s.links.toMutableList()
    for (l in slice.links) if (l !in links) links += l
    val mentions = s.mentions.toMutableList()
    for (m in slice.mentions) if (mentions.none { it.from == m.from && it.to == m.to && it.commentId == m.commentId }) mentions += m
    return s.copy(
        issues = s.issues + (issue.key to issue),
        requests = s.requests + slice.requests.associateBy { it.id },
        links = links,
        mentions = mentions,
        files = s.files + slice.files.associate { it.id to toFile(it) },
        comments = if (slice.comments.isEmpty()) s.comments else s.comments + (issue.key to slice.comments.sortedBy { it.at }),
    )
}

/** A moved issue is a new one that arrives whole: it goes in as a restore does, and takes a number of its project. */
private fun issueMoved(s: Replica, slice: IssueSlice): Replica {
    val restored = issueRestored(s, slice)
    val project = restored.projects[slice.issue.projectId] ?: return restored
    val next = maxOf(project.nextNumber, slice.issue.number + 1)
    return restored.copy(projects = restored.projects + (project.id to project.copy(nextNumber = next)))
}

/** The metadata the replica keeps of a file. An empty `comment_id` is none. */
private fun toFile(f: IssueFile): IssueFile = if (f.commentId == "") f.copy(commentId = null) else f

/**
 * A link joins two issues without editing either: `updated_at` stays. The server stores the event
 * once, on `from`, and both issues show it in their history; so does this.
 */
private fun onLink(s: Replica, e: LogEvent): Replica {
    val p = e.fields
    val link = IssueLink(kind = p.need("kind"), from = p.need("from"), to = p.need("to"))
    val links = when {
        e.kind == Kind.ISSUE_UNLINKED -> s.links - link
        link in s.links -> s.links
        else -> s.links + link
    }
    val sides = listOfNotNull(e.issueKey, link.to).filter { it in s.issues }.distinct()
    return sides.fold(s.copy(links = links)) { r, key -> withHistory(r, key, e) }
}

private fun named(from: String, text: String) = issueKeys(text).filter { it != from }

/** The description names exactly the keys of `text`: one it dropped goes, one it still names keeps the time it was first written. */
private fun describedMentions(all: List<Mention>, e: LogEvent, from: String, text: String): List<Mention> {
    val now = named(from, text)
    fun own(m: Mention) = m.from == from && m.commentId == null
    val kept = all.filter { !own(it) || it.to in now }
    val had = all.filter(::own).map { it.to }
    val added = now.filter { it !in had }.map { Mention(from = from, to = it, commentId = null, actor = e.actor, at = e.at) }
    return if (added.isNotEmpty() || kept.size != all.size) kept + added else all
}

private fun commentMentions(all: List<Mention>, e: LogEvent, from: String, id: String, body: String): List<Mention> =
    all + named(from, body).map { Mention(from = from, to = it, commentId = id, actor = e.actor, at = e.at) }

private val CLOSED = setOf(IssueStatus.Done.wire, IssueStatus.Canceled.wire)

/** A claim or a release changes who handles the issue, not the issue: `updated_at` stays. */
private fun onClaim(s: Replica, e: LogEvent): Replica {
    val issue = s.issues[e.issueKey] ?: return s
    val p = e.fields
    val claim = if (e.kind == Kind.ISSUE_CLAIMED) {
        Claim(member = p.need("member"), session = p.need("session"), label = p.text("label"), url = p.text("url"), expiresAt = p.needLong("expires_at"), renewedAt = e.at)
    } else {
        null
    }
    return withHistory(s.copy(issues = s.issues + (issue.key to issue.copy(claim = claim))), issue.key, e)
}

/** The files a comment names now belong to it. */
private fun takenByComment(files: Map<String, IssueFile>, comment: String, ids: List<String>?): Map<String, IssueFile> {
    if (ids.isNullOrEmpty()) return files
    val next = files.toMutableMap()
    for (id in ids) next[id]?.let { next[id] = it.copy(commentId = comment) }
    return next
}

/** A file comes (added, restored) or goes (removed). The issue is touched, and has it in its history, either way. */
private fun onFile(s: Replica, e: LogEvent): Replica {
    val issue = s.issues[e.issueKey] ?: return s
    val file = toFile(ZkJson.decodeFromJsonElement(IssueFile.serializer(), e.fields))
    val files = if (e.kind == Kind.FILE_REMOVED) s.files - file.id else s.files + (file.id to file)
    return withHistory(s.copy(files = files, issues = s.issues + (issue.key to issue.copy(updatedAt = e.at))), issue.key, e)
}

/** As the server matches label names. */
internal fun List<String>.hasLabel(name: String) = any { it.equals(name, ignoreCase = true) }

/**
 * The labels after an `issue.updated`. The server's change says the whole set, `from` and `to`. A local one also names
 * what it adds and removes: that goes on whatever the issue has by then, so nobody else's label drops off the screen.
 */
internal fun labelsAfter(labels: List<String>, change: JsonObject): List<String> {
    val add = change.texts("add")
    val remove = change.texts("remove")
    if (add == null && remove == null) return change.texts(TO).orEmpty()
    return (labels + add.orEmpty().filterNot(labels::hasLabel)).filterNot { remove.orEmpty().hasLabel(it) }
}

/** Events that belong to an issue's history and move its `updated_at`. */
private fun onIssue(s: Replica, e: LogEvent): Replica {
    val issue = s.issues[e.issueKey] ?: return s
    val key = issue.key
    val p = e.fields
    var next = issue.copy(updatedAt = e.at)
    var requests = s.requests
    var mentions = s.mentions
    var files = s.files
    var comments = s.comments
    when (e.kind) {
        Kind.COMMENT_CREATED -> {
            val comment = Comment(
                id = p.need("id"),
                issueKey = key,
                authorId = e.actor,
                body = p.text("body").orEmpty(),
                mentions = p.texts("mentions").orEmpty(),
                replyTo = p.text("reply_to"),
                replyToAuthor = p.text("reply_to_author"),
                at = e.at,
                local = e.seq == LOCAL_SEQ,
            )
            mentions = commentMentions(mentions, e, key, comment.id, comment.body)
            files = takenByComment(files, comment.id, p.texts("attachments"))
            comments = comments + (key to comments[key].orEmpty() + comment)
        }
        Kind.ISSUE_UPDATED -> {
            p.obj("title")?.let { next = next.copy(title = it.text(TO) ?: next.title) }
            p.obj("description")?.let {
                next = next.copy(description = it.text(TO).orEmpty())
                mentions = describedMentions(mentions, e, key, next.description)
            }
            p.obj("status")?.let {
                val to = it.text(TO) ?: next.status
                // Done and Canceled end a claim. The server's `issue.released` follows; this shows it at once.
                next = next.copy(status = to, claim = if (to in CLOSED) null else next.claim)
            }
            p.obj("assignee")?.let { next = next.copy(assigneeId = it.text(TO)) }
            p.obj("epic")?.let { next = next.copy(epicId = it.text(TO)) }
            p.obj("due_date")?.let { next = next.copy(dueDate = it.text(TO)) }
            p.obj("due_time")?.let { next = next.copy(dueTime = it.text(TO)) }
            p.obj("due_tz")?.let { next = next.copy(dueTz = it.text(TO)) }
            p.obj("due_at")?.let { next = next.copy(dueAt = it.long(TO)) }
            p.obj("complexity")?.let { next = next.copy(complexity = it.text(TO)) }
            p.obj("labels")?.let { next = next.copy(labels = labelsAfter(next.labels, it)) }
            p.obj("pull_requests")?.let { next = next.copy(pullRequests = it.texts(TO).orEmpty()) }
        }
        Kind.ISSUE_PAUSED -> next = next.copy(pausedBy = e.actor, pausedAt = e.at)
        Kind.ISSUE_RESUMED -> next = next.copy(pausedBy = null, pausedAt = null)
        Kind.REQUEST_CREATED -> {
            val request = AgentRequest(
                id = p.need("id"),
                issueKey = key,
                from = e.actor,
                to = p.need("to"),
                title = p.need("title"),
                app = p.obj("app"),
                blocks = p["blocks"] as? JsonArray ?: JsonArray(emptyList()),
                state = AgentRequest.PENDING,
                answer = null,
                createdAt = e.at,
            )
            requests = requests + (request.id to request)
        }
        Kind.REQUEST_ANSWERED -> requests[p.text("id")]?.let { r ->
            requests = requests + (r.id to r.copy(state = AgentRequest.ANSWERED, answer = toAnswer(p, e)))
        }
        Kind.REQUEST_REOPENED -> requests[p.text("id")]?.let { r ->
            requests = requests + (r.id to r.copy(state = AgentRequest.PENDING, answer = null))
        }
        Kind.REQUEST_RESOLVED -> requests[p.text("id")]?.let { r ->
            val resolved = if (p.text("outcome") == OUTCOME_WITHDRAWN) {
                r.copy(state = AgentRequest.WITHDRAWN, withdrawal = Withdrawal(reason = p.text("reason"), at = e.at, by = e.actor))
            } else {
                r.copy(
                    state = AgentRequest.ANSWERED,
                    answer = toAnswer(p.obj("answer") ?: JsonObject(emptyMap()), e).copy(via = Answer.VIA_ELSEWHERE, where = p.text("where")),
                )
            }
            requests = requests + (r.id to resolved)
        }
    }
    return withHistory(s.copy(requests = requests, mentions = mentions, files = files, comments = comments, issues = s.issues + (key to next)), key, e)
}

internal const val OUTCOME_WITHDRAWN = "withdrawn"

/** The answer an event carries: values or own words, by the event's actor at its time. */
private fun toAnswer(p: JsonObject, e: LogEvent): Answer =
    Answer(values = p.obj("values"), words = p.text("words").orNullIfEmpty(), at = e.at, by = e.actor)

private fun withHistory(s: Replica, key: String, e: LogEvent): Replica {
    val list = s.history[key].orEmpty()
    // The history fetch may have brought it before the stream did.
    if (e.seq != LOCAL_SEQ && list.any { it.seq == e.seq }) return s
    return s.copy(history = s.history + (key to list + e))
}

/** Fold the history fetched for one issue into what already arrived live: each event once, in log order, local ones last. */
fun mergeHistory(s: Replica, key: String, loaded: List<LogEvent>): Replica {
    val have = s.history[key].orEmpty()
    // The server folds a run of text saves into its last event, so for a seq both have, the fetched one knows more.
    val fetched = loaded.map { it.seq }.toSet()
    val merged = (loaded + have.filter { it.seq == LOCAL_SEQ || it.seq !in fetched })
        .sortedWith(compareBy({ it.seq == LOCAL_SEQ }, { it.seq }))
    return s.copy(history = s.history + (key to merged))
}

/** The key of the new value in a change (`{from, to}`). */
internal const val TO = "to"

private fun String?.orNullIfEmpty(): String? = this?.takeIf { it.isNotEmpty() }

internal fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

private fun JsonObject.long(name: String): Long? = (this[name] as? JsonPrimitive)?.longOrNull

private fun JsonObject.bool(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.texts(name: String): List<String>? =
    (this[name] as? JsonArray)?.mapNotNull { item -> (item as? JsonPrimitive)?.takeIf { it.isString }?.content }

private fun JsonObject.need(name: String): String = requireNotNull(text(name)) { "event without $name" }

private fun JsonObject.needLong(name: String): Long = requireNotNull((this[name] as? JsonPrimitive)?.longOrNull) { "event without $name" }
