import type { Release } from '../api'
import { dueLabel } from '../ui/dueDate'

const FIXES = 'And a bunch of bug fixes.'

export const releaseDate = ({ date }: Release) => dueLabel(date)
export const releaseTitle = (name: string, release: Release) => `${name} ${release.version} · ${releaseDate(release)}`

/** What one release brought, under `title`. */
export function ReleaseNotes({ title, release }: { title: string; release: Release }) {
  return (
    <section className="wn-release">
      <h3>{title}</h3>
      {release.changes.map((change) => (
        <div key={change.title} className="wn-change">
          <b>{change.title}</b>
          <span>{change.text}</span>
        </div>
      ))}
      {release.fixes && <p className="wn-fixes">{FIXES}</p>}
    </section>
  )
}
