import { useEffect } from 'react'
import { NavigatorBridge } from './shell/navigator'
import { OpenInApp } from './shell/OpenInApp'
import { BrowserRouter, Navigate, Route, Routes } from 'react-router'
import { endDesktopNotifications, startDesktopNotifications } from './push/desktop'
import { keepPictures } from './push/pictures'
import { useSession } from './session'
import { Invite } from './screens/Invite'
import { SignIn, Signup } from './screens/Signup'
import { Unreachable } from './screens/Unreachable'
import { outside, path } from './shell/routes'
import { WorkspaceGate } from './shell/WorkspaceGate'
import { AllProjects } from './views/AllProjects'
import { Decisions } from './views/Decisions'
import { Inbox } from './views/inbox/Inbox'
import { Issue } from './views/Issue'
import { keepEditors } from './views/keepEditors'
import { MyIssues, Projects } from './views/Lists'
import { ArchivedAddress, Epics, OpenEpic } from './views/Epics'
import { RecurrencePage } from './views/recurring/RecurrencePage'
import { RecurringList } from './views/recurring/RecurringList'
import { Project } from './views/Project'
import { Pulse } from './views/pulse/Pulse'
import { Member, Members } from './views/Members'
import { NotFound } from './views/NotFound'
import { WorkspaceSettings } from './views/WorkspaceSettings'

export function App() {
  const status = useSession((s) => s.status)
  useEffect(() => {
    void useSession.getState().boot()
  }, [])
  useEffect(() => {
    if (status === 'signed-in') {
      const stops = [startDesktopNotifications(), keepPictures(), keepEditors()]
      return () => stops.forEach((stop) => stop())
    }
    if (status === 'signed-out') endDesktopNotifications()
  }, [status])
  if (status === 'loading') return null
  // Never the sign-in form: nobody has said the session is over.
  if (status === 'unreachable') return <Unreachable />
  return (
    <BrowserRouter>
      <NavigatorBridge />
      <OpenInApp />
      <Routes>
        <Route path="/invite/:code" element={<Invite />} />
        <Route path={outside.signup} element={<Signup />} />
        {status === 'signed-in' ? (
          <Route element={<WorkspaceGate />}>
            <Route index />
            <Route path=":workspace">
              <Route index element={<Navigate to={path.decisions()} replace />} />
              <Route path="decisions/:id?" element={<Decisions />} />
              <Route path="inbox/:key?" element={<Inbox />} />
              <Route path="pulse" element={<Pulse />} />
              <Route path="my" element={<MyIssues />} />
              <Route path="all" element={<AllProjects />} />
              <Route path="projects" element={<Projects />} />
              <Route path="project/:id" element={<Project />} />
              <Route path="project/:id/view/:viewId" element={<Project />} />
              <Route path="project/:id/epics" element={<Epics />} />
              <Route path="project/:id/epic/:epicId" element={<OpenEpic />} />
              <Route path="project/:id/archived" element={<ArchivedAddress />} />
              <Route path="project/:id/recurring" element={<RecurringList />} />
              <Route path="project/:id/recurring/:recurrenceId" element={<RecurrencePage />} />
              <Route path="issue/:key" element={<Issue />} />
              <Route path="members" element={<Members />} />
              <Route path="member/:id" element={<Member />} />
              <Route path="settings" element={<WorkspaceSettings />} />
              <Route path="*" element={<NotFound />} />
            </Route>
          </Route>
        ) : (
          <Route path="*" element={<SignIn />} />
        )}
      </Routes>
    </BrowserRouter>
  )
}
