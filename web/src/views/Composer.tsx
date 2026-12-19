import { lazy, Suspense } from 'react'
import { COMMENT_PLACEHOLDER } from '../editor/placeholder'
import { useSession } from '../session'
import { Icon } from '../ui/icons'
import { Av } from '../ui/people'
import { useReplica } from '../replica/store'
import { SendButton } from './composerParts'

const loadBox = () => import('./CommentBox')
const LazyCommentBox = lazy(loadBox)

/** Starts fetching the editor's code. Safe to call again: the module is fetched once. */
export const preloadCommentBox = () => void loadBox()

/** The box before the editor's code has arrived: same shape, same words. */
function StaticBox() {
  return (
    <div className="composer-main">
      <div className="composer-row">
        <button type="button" className="attach" disabled aria-label="Attach file">
          <Icon name="paperclip" />
        </button>
        <div className="ed-comment composer-text" onPointerEnter={preloadCommentBox}>
          <p className="composer-ph">{COMMENT_PLACEHOLDER}</p>
        </div>
        <SendButton disabled onSend={() => {}} />
      </div>
    </div>
  )
}

/** A chat-style box at the end of the activity: your avatar inside it, one line, an up arrow. */
export function Composer({ issueKey }: { issueKey: string }) {
  const me = useReplica((s) => s.view.members[useSession.getState().member!.id])
  return (
    <div className="composer">
      <div className="composer-box">
        <Av member={me} size="s28" />
        <Suspense fallback={<StaticBox />}>
          <LazyCommentBox issueKey={issueKey} />
        </Suspense>
      </div>
    </div>
  )
}
