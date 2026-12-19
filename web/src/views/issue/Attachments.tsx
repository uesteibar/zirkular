import { useEffect, useMemo, useState } from 'react'
import { cancelUpload, cancelUploads, removeFileWithUndo, useUploads } from '../../replica/fileActions'
import { fileHref, formatSize, mediaKind, visibleFiles } from '../../replica/files'
import { useReplica } from '../../replica/store'
import type { IssueFile } from '../../replica/types'
import { Icon } from '../../ui/icons'
import { Viewer } from '../decision/media'
import type { Media } from '../decision/kind'
import './attachments.css'

const IN_A_COMMENT = 'In a comment'

/** The progress of a file going up, as a thin bar along the bottom of its tile or row. */
const Bar = ({ fraction }: { fraction: number }) => (
  <span className="att-bar" role="progressbar" aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(fraction * 100)}>
    <span style={{ width: `${fraction * 100}%` }} />
  </span>
)

const Remove = ({ label, onClick }: { label: string; onClick: () => void }) => (
  <button type="button" className="att-x" onClick={onClick} aria-label={label} title={label}>
    <Icon name="x" size="sm" />
  </button>
)

/**
 * The files of an issue, under the description: thumbnails for pictures, a tile for a video, a row for the rest.
 * Not there at all while the issue has none. Leaving the page cancels what is still going up.
 */
export function Attachments({ issueKey }: { issueKey: string }) {
  const files = useReplica((s) => s.view.files)
  const held = useUploads((s) => s.held)
  const uploads = useUploads((s) => s.items)
  const [viewing, setViewing] = useState<number | null>(null)
  useEffect(() => () => cancelUploads(issueKey), [issueKey])

  const list = useMemo(() => visibleFiles(files, issueKey, held), [files, issueKey, held])
  const going = uploads.filter((u) => u.issue_key === issueKey && !u.held)
  if (!list.length && !going.length) return null

  const media = list.filter((f) => mediaKind(f))
  const others = list.filter((f) => !mediaKind(f))
  const pictures = media.filter((f) => mediaKind(f) === 'image')
  const items: Media[] = pictures.map((f) => ({ key: f.id, kind: 'image', label: f.name, attachment: f.id, src: fileHref(f) }))
  const mark = (f: IssueFile) =>
    f.comment_id ? (
      <span className="att-mark" title={IN_A_COMMENT} aria-label={IN_A_COMMENT}>
        <Icon name="message-square" size="sm" />
      </span>
    ) : null

  return (
    <section className="att" aria-label="Attachments">
      <h2>Attachments</h2>
      {(media.length > 0 || going.some((u) => mediaKind(u))) && (
        <div className="att-tiles">
          {media.map((f) => {
            const kind = mediaKind(f)
            const remove = <Remove label={`Remove ${f.name}`} onClick={() => removeFileWithUndo(f.id)} />
            if (kind === 'video')
              return (
                <div className="att-tile video" key={f.id}>
                  <a href={fileHref(f)} target="_blank" rel="noreferrer noopener" aria-label={`Play ${f.name}`} title={f.name}>
                    <Icon name="play" />
                  </a>
                  {mark(f)}
                  {remove}
                </div>
              )
            return (
              <div className="att-tile" key={f.id}>
                <button type="button" onClick={() => setViewing(pictures.indexOf(f))} aria-label={`View ${f.name} larger`} title={f.name}>
                  <img src={fileHref(f)} alt="" loading="lazy" draggable={false} />
                </button>
                {mark(f)}
                {remove}
              </div>
            )
          })}
          {going
            .filter((u) => mediaKind(u))
            .map((u) => (
              <div className="att-tile going" key={u.id} title={u.name}>
                <Icon name={mediaKind(u) === 'video' ? 'play' : 'image'} />
                <Bar fraction={u.fraction} />
                <Remove label={`Cancel ${u.name}`} onClick={() => cancelUpload(u.id)} />
              </div>
            ))}
        </div>
      )}
      {(others.length > 0 || going.some((u) => !mediaKind(u))) && (
        <ul className="att-rows">
          {others.map((f) => (
            <li className="att-row" key={f.id}>
              <Icon name="file-text" size="sm" />
              <a className="att-name" href={fileHref(f)} target="_blank" rel="noreferrer noopener">
                {f.name}
              </a>
              {f.comment_id && <span className="att-in">{IN_A_COMMENT.toLowerCase()}</span>}
              <span className="att-size num">{formatSize(f.size)}</span>
              <Remove label={`Remove ${f.name}`} onClick={() => removeFileWithUndo(f.id)} />
            </li>
          ))}
          {going
            .filter((u) => !mediaKind(u))
            .map((u) => (
              <li className="att-row going" key={u.id}>
                <Icon name="file-text" size="sm" />
                <span className="att-name">{u.name}</span>
                <span className="att-size num">{formatSize(u.size)}</span>
                <Remove label={`Cancel ${u.name}`} onClick={() => cancelUpload(u.id)} />
                <Bar fraction={u.fraction} />
              </li>
            ))}
        </ul>
      )}
      {viewing !== null && items.length > 0 && <Viewer items={items} index={Math.min(viewing, items.length - 1)} onIndex={setViewing} onClose={() => setViewing(null)} />}
    </section>
  )
}
