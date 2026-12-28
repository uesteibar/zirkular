import { Chevron, Icon } from '../../ui/icons'
import { Av, AvById } from '../../ui/people'
import { ProjectIcon } from '../../ui/ProjectIcon'
import { useReplica } from '../../replica/store'
import { EpicMenuButton, EpicProgress, EpicRename, useEditingEpic } from '../../shell/EpicUi'
import type { Grouping, Lane } from './lanes'

function LaneLead({ lane, by }: { lane: Lane; by: Grouping }) {
  if (by === 'project') return <ProjectIcon id={lane.project!} size="sm" />
  if (by === 'epic') return <Icon name="layers" size="sm" />
  return lane.assignee ? <AvById id={lane.assignee} size="s16" /> : <Av size="s16" />
}

type Props = {
  lane: Lane
  by: Grouping
  count: number
  closed: boolean
  onToggle: () => void
  /** A lane that can start an issue of its own shows a `+`. */
  onAdd?: () => void
}

/** The header of a lane on the board, and of a group in the list. An epic's says how far the whole epic is, and has its menu. */
export function LaneHeader({ lane, by, count, closed, onToggle, onAdd }: Props) {
  const epic = useReplica((s) => (by === 'epic' ? s.view.epics[lane.id] : undefined))
  const renaming = useEditingEpic(lane.id, 'name')
  const fold = (
    <button className="lane-in" aria-expanded={!closed} onClick={onToggle}>
      <Chevron open={!closed} small />
      <LaneLead lane={lane} by={by} />
      <span>{lane.label}</span>
      <span className="n">{count}</span>
    </button>
  )
  return (
    <div className="lane-h">
      {onAdd || epic ? (
        <div className="lane-bar">
          {epic && renaming ? <EpicRename epic={epic} /> : fold}
          {epic && (
            <>
              <EpicProgress epicId={epic.id} />
              <EpicMenuButton epic={epic} />
            </>
          )}
          {onAdd && <button className="icon-btn lane-add" data-act="new-issue" data-tip={`New issue in ${lane.label}`} aria-label={`New issue in ${lane.label}`} onClick={onAdd}>
            <Icon name="plus" size="sm" />
          </button>}
        </div>
      ) : (
        fold
      )}
    </div>
  )
}
