import '@fontsource/geist/latin-400.css'
import '@fontsource/geist/latin-500.css'
import '@fontsource/geist/latin-600.css'
import '@fontsource/geist-mono/latin-400.css'
import '@fontsource/geist-mono/latin-500.css'
import './styles/app.css'
import './styles/shell.css'
import './styles/frame.css'
import './shell/setup/setup.css'
import './styles/editor.css'
import './styles/issue.css'
import './views/issue/relations.css'
import './views/inbox/inbox.css'
import './styles/backlog.css'
import './styles/inboxGroup.css'
import './styles/bundle.css'
import './styles/requests.css'
import './styles/views.css'
import './views/daily/daily.css'
import './views/pulse/pulse.css'

import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { App } from './App'
import { startAppWindow } from './shell/appWindow'
import { WindowStrip } from './shell/Frame'
import { startHistory } from './shell/HistoryButtons'

startAppWindow()
startHistory()
createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <WindowStrip />
    <App />
  </StrictMode>,
)

// The service worker caches the built app: in development it would only get in the way.
if (import.meta.env.PROD && 'serviceWorker' in navigator) {
  window.addEventListener('load', () => void navigator.serviceWorker.register('/sw.js'))
}
