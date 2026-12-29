import { useState } from 'react'
import { Icon } from '../ui/icons'
import { openMenu, type MenuItem } from '../ui/menu'
import { GET_STARTED, HIDE_STEPS, nextStep, STEP, type Step, type StepId } from './getStarted'
import { SetUpCard } from './setup/Card'
import { useSetUp } from './setup/useSetUp'
import { getStartedNow, hideSteps, openStep, useGetStarted } from './useGetStarted'

const STEP_NAMES: Record<StepId, string> = { [STEP.connect]: 'Connect an agent', [STEP.project]: 'Create a shared project', [STEP.issue]: 'Give it an issue' }
const STEP_ICONS: Record<StepId, string> = { [STEP.connect]: 'plug', [STEP.project]: 'box', [STEP.issue]: 'square-pen' }

const ROW = 'get-started:'
const HIDE_ROW = `${ROW}hide`

/** The three steps and the row that hides them, as a group of a menu. */
export function stepItems(steps: Step[]): MenuItem[] {
  const rows = steps.map(({ id, done }) => ({
    id: ROW + id,
    label: STEP_NAMES[id],
    group: GET_STARTED,
    lead: <Icon name={done ? 'check' : STEP_ICONS[id]} size="sm" />,
    disabled: done,
  }))
  return [...rows, { id: HIDE_ROW, label: HIDE_STEPS, group: GET_STARTED, lead: <Icon name="x" size="sm" /> }]
}

/** Whether the picked row was one of `stepItems`, and did what it says. */
export function pickStepItem(row: string): boolean {
  if (!row.startsWith(ROW)) return false
  if (row === HIDE_ROW) hideSteps()
  else openStep(row.slice(ROW.length) as StepId)
  return true
}

function openStepsMenu(anchor: Element) {
  const items = () => stepItems(getStartedNow() ?? [])
  openMenu(anchor, { sig: 'get-started', kind: 'pick', title: GET_STARTED, search: false, items: items(), itemsNow: items, selected: () => [], onPick: (id) => void pickStepItem(id) })
}

/** At the bottom of the sidebar: the card, or in the folded sidebar, which has no room for it, one button. */
export function GetStarted() {
  const steps = useGetStarted()
  const setUp = useSetUp()
  // In the panel, the steps are not here too.
  if (setUp) return setUp.place === 'card' ? <SetUpCard now={setUp} /> : null
  return steps ? <Card steps={steps} /> : null
}

function Card({ steps }: { steps: Step[] }) {
  // A step ticked before the card showed stays still.
  const [before] = useState(() => new Set(steps.filter((s) => s.done).map((s) => s.id)))
  const next = nextStep(steps)
  return (
    <>
      <section className="gs-card" aria-labelledby="gs-title">
        <div className="gs-head">
          <h2 id="gs-title">{GET_STARTED}</h2>
          <button className="icon-btn ghost" aria-label="Hide" data-tip={HIDE_STEPS} onClick={hideSteps}>
            <Icon name="x" size="sm" />
          </button>
        </div>
        {steps.map(({ id, done }) => (
          <button
            key={id}
            className={'gs-step' + (done ? ' done' : id === next ? ' next' : '')}
            disabled={done}
            aria-label={done ? `${STEP_NAMES[id]}, done` : undefined}
            onClick={() => openStep(id)}
          >
            <i className={done && !before.has(id) ? 'gs-new' : ''}>{done && <Icon name="check" />}</i>
            {STEP_NAMES[id]}
          </button>
        ))}
      </section>
      <button className="nav-item gs-rail" aria-haspopup="menu" aria-label={GET_STARTED} data-tip={GET_STARTED} data-tip-side="right" onClick={(e) => openStepsMenu(e.currentTarget)}>
        <Icon name="list-checks" />
        <i className="gs-dot" />
      </button>
    </>
  )
}
