import { goTo } from './navigator'
import { newsVersion } from './newsVersion'
import { isAt, pathIn, ROUTE } from './routes'
import { useElsewhere, type News } from './waiting'
import { WorkspaceChip } from './WorkspaceChip'

/** Where the news of a workspace is: the page I am on when it has some there too, else the other one. */
export function newsPageIn({ slug, unread, pending }: { slug: string; unread: number; pending: number }, pathname: string): string {
  const inDecisions = isAt(ROUTE.decisions, pathname, true) ? pending > 0 : !unread
  return inDecisions ? pathIn(slug).decisions() : pathIn(slug).inbox()
}

/** Version `line`: the other workspaces with something new, over the Inbox and Decisions. */
export function NewsLine() {
  const news = useElsewhere()
  if (newsVersion() !== 'line' || !news.length) return null
  const open = ({ workspace, ...n }: News) => goTo(newsPageIn({ slug: workspace.slug, ...n }, window.location.pathname))
  return (
    <div className="also" role="status">
      Also new in
      {news.map((n) => (
        <button key={n.workspace.id} onClick={() => open(n)}>
          <WorkspaceChip workspace={n.workspace} />
          <span className="also-name">{n.workspace.name}</span>
          <span className="also-n num">{n.count}</span>
        </button>
      ))}
    </div>
  )
}

/** Version `line`: the switcher says that there is some, and not how much. */
export function NewsDot() {
  const news = useElsewhere()
  if (newsVersion() !== 'line' || !news.length) return null
  return <i className="ws-dot" title="New in another workspace" role="img" aria-label="New in another workspace" />
}
