import { lazy, Suspense, useEffect } from 'react'
import { NavigatorBridge } from './shell/navigator'
import { BrowserRouter, Navigate, Route, Routes } from 'react-router'
import { useSession } from './session'
import { Invite } from './screens/Invite'
import { Login } from './screens/Login'
import { Shell } from './shell/Shell'
import { AllProjects } from './views/AllProjects'
import { Inbox } from './views/Inbox'
import { Issue } from './views/Issue'
import { MyIssues, Projects } from './views/Lists'
import { ArchivedEpics } from './views/ArchivedEpics'
import { Project } from './views/Project'
import { Member, Members } from './views/Members'
import { NotFound } from './views/NotFound'

// ZIR-59 mock: only in the dev server, so a production build carries none of it.
const MockZir59 = import.meta.env.DEV ? lazy(() => import('./mock/zir-59/Page').then((m) => ({ default: m.MockZir59 }))) : null

export function App() {
  const status = useSession((s) => s.status)
  useEffect(() => {
    void useSession.getState().boot()
  }, [])
  if (status === 'loading') return null
  return (
    <BrowserRouter>
      <NavigatorBridge />
      <Routes>
        <Route path="/invite/:code" element={<Invite />} />
        {status === 'signed-in' ? (
          <Route element={<Shell />}>
            <Route index element={<Navigate to="/inbox" replace />} />
            <Route path="inbox/:id?" element={<Inbox />} />
            <Route path="my" element={<MyIssues />} />
            <Route path="all" element={<AllProjects />} />
            <Route path="projects" element={<Projects />} />
            <Route path="project/:id" element={<Project />} />
            <Route path="project/:id/epic/:epicId" element={<Project />} />
            <Route path="project/:id/archived" element={<ArchivedEpics />} />
            <Route path="issue/:key" element={<Issue />} />
            {MockZir59 && (
              <Route
                path="mock/zir-59"
                element={
                  <Suspense>
                    <MockZir59 />
                  </Suspense>
                }
              />
            )}
            <Route path="members" element={<Members />} />
            <Route path="member/:id" element={<Member />} />
            <Route path="*" element={<NotFound />} />
          </Route>
        ) : (
          <Route path="*" element={<Login />} />
        )}
      </Routes>
    </BrowserRouter>
  )
}
