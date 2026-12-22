import '@fontsource/geist/latin-400.css'
import '@fontsource/geist/latin-500.css'
import '@fontsource/geist/latin-600.css'
import '@fontsource/geist-mono/latin-400.css'
import '@fontsource/geist-mono/latin-500.css'
import './styles/app.css'
import './styles/shell.css'
import './styles/editor.css'
import './styles/issue.css'
import './views/issue/relations.css'
import './views/inbox/inbox.css'
import './styles/backlog.css'
import './styles/inboxGroup.css'
import './styles/bundle.css'
import './styles/requests.css'
import './views/daily/daily.css'
import './views/pulse/pulse.css'

import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { App } from './App'

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
)

// The service worker caches the built app: in development it would only get in the way.
if (import.meta.env.PROD && 'serviceWorker' in navigator) {
  window.addEventListener('load', () => void navigator.serviceWorker.register('/sw.js'))
}
