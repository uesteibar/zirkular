import { SetUpPanel } from './Panel'
import { useSetUp } from './useSetUp'
import { useSteps } from './useSteps'

/** The first steps of a new workspace: what they do by themselves, and their panel. The card is in the sidebar. */
export function SetUpHost() {
  const now = useSetUp()
  useSteps(now)
  return now?.place === 'picture' || now?.place === 'panel' ? <SetUpPanel now={now} /> : null
}
