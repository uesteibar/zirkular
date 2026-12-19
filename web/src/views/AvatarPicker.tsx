import { useRef, useState } from 'react'
import { removePicture, setPicture } from '../replica/actions'
import type { Member } from '../replica/types'
import { Av } from '../ui/people'
import { PictureError, squareImage } from './squareImage'

/** The picture of the signed-in person on their own profile: the avatar is the control. */
export function AvatarPicker({ member, children }: { member: Member; children: React.ReactNode }) {
  const input = useRef<HTMLInputElement>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const run = async (work: () => Promise<string | null>) => {
    setBusy(true)
    setError(null)
    try {
      setError(await work())
    } catch (e) {
      setError(e instanceof PictureError ? e.message : 'Could not use that picture.')
    } finally {
      setBusy(false)
    }
  }

  const choose = (file: File | undefined) => {
    // The same file can be chosen again later.
    if (input.current) input.current.value = ''
    if (file) void run(async () => setPicture(await squareImage(file)))
  }

  return (
    <div className="profile">
      <button className="avatar-pick" type="button" aria-label="Change picture" disabled={busy} onClick={() => input.current?.click()}>
        <Av member={member} size="s72" />
      </button>
      <input ref={input} type="file" accept="image/*" hidden onChange={(e) => choose(e.target.files?.[0])} />
      <div>
        {children}
        <div className="pick-actions">
          <button className="btn ghost" type="button" disabled={busy} onClick={() => input.current?.click()}>
            Change picture
          </button>
          {member.avatar_image && (
            <button className="btn ghost" type="button" disabled={busy} onClick={() => void run(removePicture)}>
              Remove picture
            </button>
          )}
        </div>
        {error && (
          <p className="pick-error" role="alert">
            {error}
          </p>
        )}
      </div>
    </div>
  )
}
