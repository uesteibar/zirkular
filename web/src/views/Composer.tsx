import { lazy, Suspense, useEffect, type KeyboardEvent } from 'react'
import { COMMENT_PLACEHOLDER } from '../editor/placeholder'
import { useSession } from '../session'
import { Icon } from '../ui/icons'
import { Av, useMember } from '../ui/people'
import { staysWaiting } from '../lazyChunk'
import { useReplica } from '../replica/store'
import { SendButton } from './composerParts'
import { useReply } from './replyTarget'
import { holdDrafted } from './unsent'

const loadBox = () => import('./CommentBox')
const LazyCommentBox = lazy(() => staysWaiting(loadBox))

/** Starts fetching the editor's code. Safe to call again: the module is fetched once. */
export const preloadCommentBox = () => void loadBox().catch(() => {})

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

/** The comment being answered, above the text: who, the start of it, and a way to drop it. */
function ReplyBar({ author, text }: { author: string; text: string }) {
  const who = useMember(author)?.short ?? 'someone'
  return (
    <div className="replybar">
      <Icon name="reply" size="sm" />
      <span className="lbl">
        Replying to <b>{who}</b>
      </span>
      <span className="txt">{text}</span>
      <button type="button" className="x" aria-label="Cancel reply" data-tip="Cancel reply (Esc)" onClick={() => useReply.getState().cancel()}>
        <Icon name="x" size="sm" />
      </button>
    </div>
  )
}

/** A chat-style box at the end of the activity: your avatar inside it, one line, an up arrow. */
export function Composer({ issueKey }: { issueKey: string }) {
  const me = useReplica((s) => s.view.members[useSession.getState().member!.id])
  const target = useReply((s) => (s.target?.issueKey === issueKey ? s.target : null))
  // A reply set on one issue is not carried to the next.
  useEffect(() => () => useReply.getState().cancel(), [issueKey])
  // The files a draft holds are kept off the issue's list, also before the box has loaded.
  useEffect(() => holdDrafted(issueKey), [issueKey])
  // Esc drops the reply, and only while there is one: any other Esc goes on to where it was going.
  const onKeyDown = (e: KeyboardEvent) => {
    if (e.key !== 'Escape' || !target) return
    e.preventDefault()
    e.stopPropagation()
    useReply.getState().cancel()
  }
  return (
    <div className="composer">
      <div className={'composer-box' + (target ? ' replying' : '')} onKeyDown={onKeyDown}>
        {target && <ReplyBar author={target.author} text={target.text} />}
        <div className="composer-in">
          <Av member={me} size="s28" />
          <Suspense fallback={<StaticBox />}>
            <LazyCommentBox issueKey={issueKey} />
          </Suspense>
        </div>
      </div>
    </div>
  )
}
