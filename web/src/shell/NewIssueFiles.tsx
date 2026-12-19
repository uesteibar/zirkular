import { useState } from 'react'
import { removePending, useUploads } from '../replica/fileActions'
import { mediaKind } from '../replica/files'
import { FileRow, FileTile, GoingRow, GoingTile, imageItems } from '../views/issue/Attachments'
import { Viewer } from '../views/decision/media'
import '../views/issue/attachments.css'

/**
 * The files of the issue being written, under its description, in the look of the issue page's Attachments:
 * a tile for a picture or video, a row for the rest. A picture in the text is not listed until it is still going up.
 */
export function NewIssueFiles({ scope }: { scope: string }) {
  const pending = useUploads((s) => s.pending)
  const items = useUploads((s) => s.items)
  const [viewing, setViewing] = useState<number | null>(null)

  const attached = Object.values(pending)
    .filter((f) => f.scope === scope && !f.inline)
    .sort((a, b) => a.at - b.at || a.id.localeCompare(b.id))
  const going = items.filter((u) => u.issue_key === scope)
  if (!attached.length && !going.length) return null

  const media = attached.filter((f) => mediaKind(f))
  const pictures = media.filter((f) => mediaKind(f) === 'image')
  const others = attached.filter((f) => !mediaKind(f))
  const goingMedia = going.filter((u) => mediaKind(u))
  const goingOthers = going.filter((u) => !mediaKind(u))

  return (
    <section className="att ni-files" aria-label="Attachments">
      <h2>Attachments</h2>
      {(media.length > 0 || goingMedia.length > 0) && (
        <div className="att-tiles">
          {media.map((f) => (
            <FileTile key={f.id} file={f} onView={() => setViewing(pictures.indexOf(f))} onRemove={() => removePending(f.id)} />
          ))}
          {goingMedia.map((u) => (
            <GoingTile key={u.id} upload={u} />
          ))}
        </div>
      )}
      {(others.length > 0 || goingOthers.length > 0) && (
        <ul className="att-rows">
          {others.map((f) => (
            <FileRow key={f.id} file={f} onRemove={() => removePending(f.id)} />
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
