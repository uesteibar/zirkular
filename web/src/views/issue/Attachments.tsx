import { useEffect, useMemo, useState } from 'react'
import { cancelUpload, cancelUploads, removeFileWithUndo, useUploads, type Uploading } from '../../replica/fileActions'
import { fileHref, formatSize, mediaKind, referencedFileIds, videoPageHref, visibleFiles } from '../../replica/files'
import { useReplica } from '../../replica/store'
import type { IssueFile } from '../../replica/types'
import { Icon } from '../../ui/icons'
import { Viewer } from '../decision/media'
import type { Media } from '../decision/kind'
import './attachments.css'

const IN_A_COMMENT = 'In a comment'

/** The progress of a file going up, as a thin bar along the bottom of its tile or row. */
export const Bar = ({ fraction }: { fraction: number }) => (
  <span className="att-bar" role="progressbar" aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(fraction * 100)}>
    <span style={{ width: `${fraction * 100}%` }} />
  </span>
)

export const Remove = ({ label, onClick }: { label: string; onClick: () => void }) => (
  <button type="button" className="att-x" onClick={onClick} aria-label={label} title={label}>
    <Icon name="x" size="sm" />
  </button>
)

/** The thumbnail of a picture or the tile of a video. `onView` opens a picture larger; a video opens in its own tab. */
export function FileTile({ file, onView, onRemove, mark = true }: { file: IssueFile; onView: () => void; onRemove?: () => void; mark?: boolean }) {
  const video = mediaKind(file) === 'video'
  return (
    <div className={'att-tile' + (video ? ' video' : '')}>
      {video ? (
        <a href={videoPageHref(file)} target="_blank" rel="noreferrer noopener" aria-label={`Play ${file.name}`} title={file.name}>
          <Icon name="play" />
        </a>
      ) : (
        <button type="button" onClick={onView} aria-label={`View ${file.name} larger`} title={file.name}>
          <img src={fileHref(file)} alt="" loading="lazy" draggable={false} />
        </button>
      )}
      {mark && file.comment_id && (
        <span className="att-mark" title={IN_A_COMMENT} aria-label={IN_A_COMMENT}>
          <Icon name="message-square" size="sm" />
        </span>
      )}
      {onRemove && <Remove label={`Remove ${file.name}`} onClick={onRemove} />}
    </div>
  )
}

/** A file that is not shown in place: its name opens or downloads it. */
export function FileRow({ file, onRemove, mark = true }: { file: IssueFile; onRemove?: () => void; mark?: boolean }) {
  return (
    <li className="att-row">
      <Icon name="file-text" size="sm" />
      <a className="att-name" href={fileHref(file)} target="_blank" rel="noreferrer noopener">
        {file.name}
      </a>
      {mark && file.comment_id && <span className="att-in">{IN_A_COMMENT.toLowerCase()}</span>}
      <span className="att-size num">{formatSize(file.size)}</span>
      {onRemove && <Remove label={`Remove ${file.name}`} onClick={onRemove} />}
    </li>
  )
}

/** The tile of a picture or video still going up, with the way to cancel it. */
export const GoingTile = ({ upload }: { upload: Uploading }) => (
  <div className="att-tile going" title={upload.name}>
    <Icon name={mediaKind(upload) === 'video' ? 'play' : 'image'} />
    <Bar fraction={upload.fraction} />
    <Remove label={`Cancel ${upload.name}`} onClick={() => cancelUpload(upload.id)} />
  </div>
)

/** The row of a file still going up. */
export const GoingRow = ({ upload }: { upload: Uploading }) => (
  <li className="att-row going">
    <Icon name="file-text" size="sm" />
    <span className="att-name">{upload.name}</span>
    <span className="att-size num">{formatSize(upload.size)}</span>
    <Remove label={`Cancel ${upload.name}`} onClick={() => cancelUpload(upload.id)} />
    <Bar fraction={upload.fraction} />
  </li>
)

export const imageItems = (pictures: IssueFile[]): Media[] => pictures.map((f) => ({ key: f.id, kind: 'image', label: f.name, attachment: f.id, src: fileHref(f) }))

/** The files a comment carries that its text does not already show, under the text. */
export function CommentFiles({ comment, body }: { comment: string; body: string }) {
  const files = useReplica((s) => s.view.files)
  const [viewing, setViewing] = useState<number | null>(null)
  const shown = useMemo(() => referencedFileIds(body), [body])
  const mine = useMemo(
    () =>
      Object.values(files)
        .filter((f) => f.comment_id === comment && !shown.has(f.id))
        .sort((a, b) => a.at - b.at),
    [files, comment, shown],
  )
  if (!mine.length) return null
  const media = mine.filter((f) => mediaKind(f))
  const pictures = media.filter((f) => mediaKind(f) === 'image')
  const others = mine.filter((f) => !mediaKind(f))
  return (
    <div className="att att-comment">
      {media.length > 0 && (
        <div className="att-tiles">
          {media.map((f) => (
            <FileTile key={f.id} file={f} mark={false} onView={() => setViewing(pictures.indexOf(f))} />
          ))}
        </div>
      )}
      {others.length > 0 && (
        <ul className="att-rows">
          {others.map((f) => (
            <FileRow key={f.id} file={f} mark={false} />
          ))}
        </ul>
      )}
      {viewing !== null && pictures.length > 0 && <Viewer items={imageItems(pictures)} index={Math.min(viewing, pictures.length - 1)} onIndex={setViewing} onClose={() => setViewing(null)} />}
    </div>
  )
}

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
  const goingMedia = going.filter((u) => mediaKind(u))
  const goingOthers = going.filter((u) => !mediaKind(u))

  return (
    <section className="att" aria-label="Attachments">
      <h2>Attachments</h2>
      {(media.length > 0 || goingMedia.length > 0) && (
        <div className="att-tiles">
          {media.map((f) => (
            <FileTile key={f.id} file={f} onView={() => setViewing(pictures.indexOf(f))} onRemove={() => removeFileWithUndo(f.id)} />
          ))}
          {goingMedia.map((u) => (
            <GoingTile key={u.id} upload={u} />
          ))}
        </div>
      )}
      {(others.length > 0 || goingOthers.length > 0) && (
        <ul className="att-rows">
          {others.map((f) => (
            <FileRow key={f.id} file={f} onRemove={() => removeFileWithUndo(f.id)} />
          ))}
          {goingOthers.map((u) => (
            <GoingRow key={u.id} upload={u} />
          ))}
        </ul>
      )}
      {viewing !== null && pictures.length > 0 && <Viewer items={imageItems(pictures)} index={Math.min(viewing, pictures.length - 1)} onIndex={setViewing} onClose={() => setViewing(null)} />}
    </section>
  )
}
