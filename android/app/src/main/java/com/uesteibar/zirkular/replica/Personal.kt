package com.uesteibar.zirkular.replica

/** A personal project has an owner; a shared one has none. */
fun isPersonal(project: Project?): Boolean = !project?.ownerId.isNullOrEmpty()

/** The project that is the person's own. One who was let into someone else's does not get a second one. */
fun personalProject(projects: Map<String, Project>, memberId: String): Project? =
    projects.values.firstOrNull { it.ownerId == memberId }

/** Every project, the person's own first: it is a group of its own, ahead of the shared ones. */
fun projectsPersonalFirst(r: Replica, memberId: String): List<Project> {
    val own = personalProject(r.projects, memberId)
    return listOfNotNull(own) + sortedProjects(r).filter { it.id != own?.id }
}
