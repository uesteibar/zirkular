import { Link } from 'react-router'
import { Topbar } from '../shell/Topbar'
import { path } from '../shell/routes'

export function NotFound() {
  return (
    <>
      <Topbar crumbs={<b>Not found</b>} />
      <div className="content">
        <div className="empty">
          <div>
            <h2>Nothing here</h2>
            <p>
              <Link to={path.decisions()}>Go to Decisions</Link>
            </p>
          </div>
        </div>
      </div>
    </>
  )
}
