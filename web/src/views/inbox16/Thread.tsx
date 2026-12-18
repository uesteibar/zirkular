import { Link, useNavigate } from 'react-router'
import type { AgentRequest } from '../../replica/types'
import { Icon } from '../../ui/icons'
import { Pips, AcceptRecommended, useAnswers, useGroupKeys, type Group } from './shared'
import { answerSummary } from '../requestGroups'
import { TYPE_LABEL } from '../requests'
import { neighbour, nextOpenId, recommendedPicks } from './groupModel'
import { inboxTo } from './variant'

const recommended = (r: AgentRequest) => r.options.find((o) => o.recommended)?.label

/**
 * C · Threaded list. The requests of an issue are child rows under its row in the list; the detail
 * shows one request at a time, as a single request does.
 */
export function ThreadChildren({ g, selectedId }: { g: Group; selectedId: string | undefined }) {
  return (
    <div className="th-children" role="list">
      {g.requests.map((r) => {
        const done = r.state === 'answered'
        const rec = recommended(r)
        return (
          <Link
            key={r.id}
            className={'th-child' + (r.id === selectedId ? ' on' : '') + (done ? ' done' : '')}
            to={inboxTo('c', r.id)}
            role="listitem"
            data-child={r.id}
          >
            <Pips rs={[r]} />
            <span className="th-main">
              <span className="th-q">{r.title}</span>
              <span className="th-sub">
                {done ? (
                  <span className="th-t">{answerSummary(r)}</span>
                ) : rec ? (
                  <>
                    <i className="rec-dot" />
                    <span className="th-t">{rec}</span>
                  </>
                ) : (
                  <span className="th-t">{TYPE_LABEL[r.type]}</span>
                )}
              </span>
            </span>
          </Link>
        )
      })}
    </div>
  )
}

/** The slim header over a request that is one of several: where it sits, prev and next, and the bulk action. */
export function ThreadBar({ g, r, onEdge }: { g: Group; r: AgentRequest; onEdge: (dir: 1 | -1) => void }) {
  const navigate = useNavigate()
  const rs = g.requests
  const ids = rs.map((x) => x.id)
  const at = ids.indexOf(r.id)
  const { accept } = useAnswers(rs)
  const picks = recommendedPicks(rs).length
  const go = (id: string | null) => id && void navigate(inboxTo('c', id))

  useGroupKeys({
    move: (dir) => {
      const next = neighbour(ids, r.id, dir)
      if (next) go(next)
      else onEdge(dir)
    },
  })

  // Accepting answers the recommended ones; if this request is one of them, move on to the next open one.
  const acceptAll = () =>
    accept((picked) => {
      const done = picked.map((x) => x.id)
      if (!done.includes(r.id)) return
      go(nextOpenId(rs.map((x) => (done.includes(x.id) ? { ...x, state: 'answered' as const } : x)), r.id))
    })

  const prev = ids[at - 1]
  const next = ids[at + 1]
  return (
    <div className="th-bar">
      <span className="th-pos" role="status">
        <span className="key th-key">{g.issue_key}</span>
        <span className="num">
          {at + 1} of {rs.length}
        </span>
      </span>
      {picks > 0 && <AcceptRecommended n={picks} accept={acceptAll} />}
      <span className="th-nav">
        <Link className={'icon-btn' + (prev ? '' : ' off')} to={inboxTo('c', prev ?? r.id)} aria-label="Previous request" aria-disabled={!prev} tabIndex={prev ? 0 : -1}>
          <Icon name="chevron-up" />
        </Link>
        <Link className={'icon-btn' + (next ? '' : ' off')} to={inboxTo('c', next ?? r.id)} aria-label="Next request" aria-disabled={!next} tabIndex={next ? 0 : -1}>
          <Icon name="chevron-down" />
        </Link>
      </span>
    </div>
  )
}

