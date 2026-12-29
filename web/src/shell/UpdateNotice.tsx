import { useEffect, useMemo } from 'react'
import type { Release } from '../api'
import { copyText } from '../ui/clipboard'
import { Icon } from '../ui/icons'
import { Panel } from '../ui/popover'
import { useUi } from '../ui/state'
import { showToast } from '../ui/toast'
import { railTip } from './railTip'
import { releaseDate, ReleaseNotes, releaseTitle, SOURCE_NAMES } from './ReleaseNotes'
import { closeUpdate, hideUpdate, openUpdate, updateLabel, useAskForUpdate, useShownUpdate, useUpdate } from './useUpdate'

/** The line above the account row of the sidebar, while a newer release is out. */
export function UpdateLine() {
  const notice = useShownUpdate()
  const rail = useUi((s) => s.sideRail)
  const open = useUpdate((s) => !!s.open)
  if (!notice) return null
  const label = updateLabel(notice)
  return (
    <button
      className={'nav-item update-line' + (open ? ' open' : '')}
      aria-haspopup="dialog"
      aria-expanded={open}
      aria-label={label}
      onClick={(e) => (open ? closeUpdate() : openUpdate(e.currentTarget))}
      {...railTip(rail, label)}
    >
      <Icon name="circle-arrow-up" />
      <span className="nav-label">{label}</span>
    </button>
  )
}

/** What the newer releases bring. The only one needs no name: the card's title has it. */
function NewerReleases({ releases }: { releases: Release[] }) {
  if (!releases.length) return null
  const title = (release: Release) => (releases.length > 1 ? releaseTitle(SOURCE_NAMES.server, release) : releaseDate(release))
  return (
    <div className="wn-list" tabIndex={0} data-quiet-focus>
      {releases.map((release) => (
        <ReleaseNotes key={release.version} title={title(release)} release={release} />
      ))}
    </div>
  )
}

/** Asks for the newer release, and draws its card: over the line, or as a sheet on a phone. */
export function UpdateCardHost() {
  useAskForUpdate()
  const notice = useShownUpdate()
  const anchor = useUpdate((s) => s.open)
  const at = useMemo(() => ({ current: anchor }), [anchor])
  useEffect(() => closeUpdate, [])
  if (!notice || !anchor) return null
  const title = `Zirkular server ${notice.newest} is out`
  const close = () => {
    closeUpdate()
    if (anchor instanceof HTMLElement) anchor.focus({ preventScroll: true })
  }
  const copy = () => void copyText(notice.command).then((ok) => showToast(ok ? 'Copied' : 'Copy failed', ok ? 'copy' : 'x'))
  return (
    <Panel anchor={at} title={title} onClose={close} className="update-card" above>
      {/* A phone's sheet has its own heading. */}
      <h2 className="update-title">{title}</h2>
      <NewerReleases releases={notice.releases} />
      <p>This server runs {notice.current}. To update, run this on it:</p>
      <div className="codebox">
        <code className="url">{notice.command}</code>
        <button className="btn" onClick={copy}>
          <Icon name="copy" size="sm" />
          Copy
        </button>
      </div>
      <div className="update-foot">
        {notice.notes && !notice.releases.length && (
          <a href={notice.notes} target="_blank" rel="noreferrer">
            What’s new
            <Icon name="arrow-up-right" size="sm" />
          </a>
        )}
        <button onClick={() => hideUpdate(notice.newest)}>Hide this version</button>
      </div>
    </Panel>
  )
}
