import { cancelUpload, type Uploading } from '../replica/fileActions'
import { Icon } from '../ui/icons'

/** The files on their way up for what is being written, as chips of a `composer-files` list: how far each is, and a way to stop it. */
export function UploadChips({ uploads }: { uploads: Uploading[] }) {
  return uploads.map((u) => (
    <li className="composer-chip going" key={u.id}>
      <Icon name="file-text" size="sm" />
      <span className="name">{u.name}</span>
      <span className="size num">{Math.round(u.fraction * 100)}%</span>
      <button type="button" onClick={() => cancelUpload(u.id)} aria-label={`Cancel ${u.name}`} title="Cancel">
        <Icon name="x" size="sm" />
      </button>
      <span className="att-bar" role="progressbar" aria-valuenow={Math.round(u.fraction * 100)} aria-valuemin={0} aria-valuemax={100}>
        <span style={{ width: `${u.fraction * 100}%` }} />
      </span>
    </li>
  ))
}
