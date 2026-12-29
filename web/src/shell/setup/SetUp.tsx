import { SetUpPage } from './Page'
import { SetUpPanel } from './Panel'
import { useSetUp } from './useSetUp'
import { useSteps } from './useSteps'

/** The first steps of a new workspace: what they do by themselves, their panel, and a phone's page. The card is in the sidebar. */
export function SetUpHost() {
  const now = useSetUp()
  useSteps(now)
  if (now?.place === 'page') return <SetUpPage now={now} />
  return now?.place === 'picture' || now?.place === 'panel' ? <SetUpPanel now={now} /> : null
}
