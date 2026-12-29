import { useEffect } from 'react'
import { Link, Navigate, useNavigate, useParams } from 'react-router'
import { useShallow } from 'zustand/react/shallow'
import { archivedEpics, projectEpics } from '../replica/select'
import { useReplica } from '../replica/store'
import type { Epic } from '../replica/types'
import { EpicDescribe } from '../shell/EpicDescription'
import { EpicMenuButton, EpicProgress, EpicRename, toggleEpicArchived, useEditingEpic } from '../shell/EpicUi'
import { openNewEpic } from '../shell/epics'
import { path } from '../shell/routes'
import { Sep, Topbar } from '../shell/Topbar'
import { Icon } from '../ui/icons'
import { ProjectIcon } from '../ui/ProjectIcon'
import { Rich } from '../ui/rich'
import { NotFound } from './NotFound'
import { showOnlyEpic } from './saved/page'

/** The epics of a project: the live ones with how far they are, and the archived ones under them. */
export function Epics() {
  const { id = '' } = useParams()
  const project = useReplica((s) => s.view.projects[id])
  const live = useReplica(useShallow((s) => projectEpics(s.view, id)))
  const archived = useReplica(useShallow((s) => archivedEpics(s.view, id)))
  if (!project) return <NotFound />
  const crumbs = (
    <>
      <Link className="crumb-proj hide-m" to={path.project(id)}>
        <ProjectIcon id={id} size="sm" />
        {project.name}
      </Link>
      <Sep />
      <b>Epics</b>
    </>
  )
  return (
    <>
      <Topbar crumbs={crumbs} right={<NewEpicButton projectId={id} />} back={path.project(id)} />
      <div className="content">
        <div className="page epics-page">
          {live.length > 0 ? (
            <div className="m-list">
              {live.map((e) => (
                <EpicRow key={e.id} epic={e} />
              ))}
            </div>
          ) : (
            <div className="epics-none">
              <p>{archived.length ? 'No live epics.' : 'No epics yet. An epic groups issues of a project that belong together.'}</p>
              <NewEpicButton projectId={id} />
            </div>
          )}
          {archived.length > 0 && <ArchivedEpics epics={archived} />}
        </div>
      </div>
    </>
  )
}

const NewEpicButton = ({ projectId }: { projectId: string }) => (
  <button className="btn" data-act="new-epic" aria-label="New epic" onClick={(e) => openNewEpic({ projectId, anchor: e.currentTarget })}>
    <Icon name="plus" size="sm" />
    <span className="lbl">New epic</span>
  </button>
)

/** The name opens the project filtered to the epic; its menu renames and describes it here. */
function EpicRow({ epic }: { epic: Epic }) {
  const renaming = useEditingEpic(epic.id, 'name')
  const describing = useEditingEpic(epic.id, 'description')
  return (
    <div className="m-row epic-row">
      <span className="proj-icon">
        <Icon name="layers" />
      </span>
      <div className="epic-words">
        {renaming ? (
          <EpicRename epic={epic} />
        ) : (
          <Link className="m-name epic-open" to={path.epic(epic.project_id, epic.id)}>
            {epic.name}
          </Link>
        )}
        {describing ? (
          <EpicDescribe epic={epic} />
        ) : (
          epic.description && (
            <div className="m-role epic-desc">
              <Rich text={epic.description} />
            </div>
          )
        )}
      </div>
      <EpicProgress epicId={epic.id} />
      <EpicMenuButton epic={epic} />
    </div>
  )
}

function ArchivedEpics({ epics }: { epics: Epic[] }) {
  const counts = useReplica(useShallow((s) => epics.map((e) => Object.values(s.view.issues).filter((i) => i.epic_id === e.id).length)))
  return (
    <section aria-labelledby="archived-epics">
      <h2 className="epics-h" id="archived-epics">
        Archived
      </h2>
      <div className="m-list">
        {epics.map((e, n) => (
          <div key={e.id} className="m-row archived-row">
            <Icon name="layers" size="sm" />
            <Link className="m-name" to={path.epic(e.project_id, e.id)}>
              {e.name}
            </Link>
            <span className="m-stat">
              {counts[n]} {counts[n] === 1 ? 'issue' : 'issues'}
            </span>
            <button className="btn" onClick={() => toggleEpicArchived(e.id)}>
              Unarchive
            </button>
          </div>
        ))}
      </div>
    </section>
  )
}

/** The address the archived epics had when they had a list of their own. */
export function ArchivedAddress() {
  const { id = '' } = useParams()
  return <Navigate to={path.epics(id)} replace />
}

/** The address of an epic leads to its project, with only that epic's issues. One that is not here yet waits for the app to catch up. */
export function OpenEpic() {
  const { id = '', epicId = '' } = useParams()
  const there = useReplica((s) => s.view.epics[epicId]?.project_id === id)
  const caughtUp = useReplica((s) => s.caughtUp)
  const navigate = useNavigate()
  useEffect(() => {
    if (!there) return
    showOnlyEpic(id, epicId)
    void navigate(path.project(id), { replace: true })
  }, [there, id, epicId, navigate])
  return !there && caughtUp ? <NotFound /> : null
}
