import { useState } from 'react'
import { fileHref, mediaKind } from '../replica/files'
import { useUploads } from '../replica/fileActions'
import { useReplica } from '../replica/store'
import { Viewer } from '../views/decision/media'
import type { Media } from '../views/decision/kind'
import { Icon } from './icons'

const GONE = 'File removed'

/**
 * A picture or video from one of the issue's files, on its own line at the width of the text.
 * What it is comes from the replica, or from the upload that made it (the type the server decided), never from the text that names it.
 * A click on a picture opens the viewer used for requests; a video plays where it is.
 */
export function FileMedia({ id, alt }: { id: string; alt: string }) {
  // A file still waiting for its issue (the new-issue dialog) is not in the replica, and only its uploader can see it.
  const known = useReplica((s) => s.view.files[id])
  const waiting = useUploads((s) => s.pending[id])
  const file = known ?? waiting
  const [open, setOpen] = useState(false)
  if (!file) return <span className="md-file gone">{alt ? `${alt} · ${GONE}` : GONE}</span>
  const href = fileHref(file)
  const kind = mediaKind(file)
  if (kind === 'video')
    return (
      <span className="md-file">
        <video className="md-file-video" src={href} controls playsInline preload="metadata" aria-label={alt || file.name} />
      </span>
    )
  if (kind === 'image') {
    const label = alt || file.name
    const items: Media[] = [{ key: file.id, kind: 'image', label, attachment: file.id, src: href }]
    return (
      <span className="md-file">
        <button type="button" className="md-file-btn" onClick={() => setOpen(true)} aria-label={`View ${label} larger`}>
          <img className="md-file-img" src={href} alt={alt} loading="lazy" draggable={false} />
        </button>
        {open && <Viewer items={items} index={0} onIndex={() => {}} onClose={() => setOpen(false)} />}
      </span>
    )
  }
  // Not something a page shows: it is offered as a download, whatever the text called it.
  return (
    <a className="md-file md-file-link" href={href} target="_blank" rel="noreferrer noopener">
      <Icon name="file-text" size="sm" />
      {file.name}
    </a>
  )
}
