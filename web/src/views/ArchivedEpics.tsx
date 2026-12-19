import { Link, useParams } from 'react-router'
import { useShallow } from 'zustand/react/shallow'
import { archivedEpics } from '../replica/select'
import { useReplica } from '../replica/store'
import { toggleEpicArchived } from '../shell/EpicUi'
import { path } from '../shell/routes'
import { Topbar } from '../shell/Topbar'
import { ProjectIcon } from '../ui/ProjectIcon'
import { Icon } from '../ui/icons'
import { NotFound } from './NotFound'

/** The archived epics of a project as a plain list: name, how many issues stay in it, Unarchive. */
export function ArchivedEpics() {
  const { id = '' } = useParams()
  const project = useReplica((s) => s.view.projects[id])
  const epics = useReplica(useShallow((s) => archivedEpics(s.view, id)))
  const counts = useReplica(useShallow((s) => Object.fromEntries(epics.map((e) => [e.id, Object.values(s.view.issues).filter((i) => i.epic_id === e.id).length]))))
  if (!project) return <NotFound />
  const crumbs = (
    <>
      <Link className="crumb-proj hide-m" to={path.project(project.id)}>
        <ProjectIcon id={project.id} size="sm" />
        {project.name}
      </Link>
      <b>Archived epics</b>
    </>
  )
  return (
    <>
      <Topbar crumbs={crumbs} back={path.project(project.id)} />
      <div className="content">
        {epics.length ? (
          <div className="m-list">
            {epics.map((e) => (
              <div key={e.id} className="m-row archived-row">
                <Icon name="layers" size="sm" />
                <Link className="m-name" to={path.project(project.id, e.id)}>
                  {e.name}
                </Link>
                <span className="m-stat">
                  {counts[e.id]} {counts[e.id] === 1 ? 'issue' : 'issues'}
                </span>
                <button className="btn" onClick={() => toggleEpicArchived(e.id)}>
                  Unarchive
                </button>
              </div>
            ))}
          </div>
        ) : (
          <div className="m-role">No archived epics.</div>
        )}
      </div>
    </>
  )
}
