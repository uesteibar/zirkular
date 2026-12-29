import { removeFile, uploadFile, useUploads, type Uploading } from '../../replica/fileActions'
import { mediaKind } from '../../replica/files'
import { useReplica } from '../../replica/store'
import type { AgentRequest, IssueFile } from '../../replica/types'
import { showToast } from '../../ui/toast'
import { sentBy } from '../unsent'

/** What the attach button of an answer offers. */
export const PICTURE_TYPES = 'image/*,video/*'

const notShown = (name: string) => `${name} was not added. An answer takes only pictures and videos the app can show`
const tooLate = (name: string) => `${name} was not added. The request is closed`

/** What the uploads of an answer are listed under: neither the issue's files nor its comment box counts them. */
const scopeOf = (requestId: string) => `answer:${requestId}`

export const uploadsOf = (items: Uploading[], requestId: string) => items.filter((u) => u.issue_key === scopeOf(requestId))

/** Whether a picture for this answer is on its way: it cannot be sent then. */
export const uploadingTo = (requestId: string) => uploadsOf(useUploads.getState().items, requestId).length > 0

/**
 * Uploads a picture for the answer to `r`. It is a file of the issue from then on, whatever becomes of the answer, as
 * a picture of a description is. Resolves to null after a toast. `inline`: it is a picture or a video; nothing else is uploaded.
 */
export async function uploadPicture(r: AgentRequest, file: File, inline: boolean): Promise<IssueFile | null> {
  const refuse = (why: string) => {
    showToast(why, 'x')
    return null
  }
  if (!inline) return refuse(notShown(file.name))
  const stillMine = sentBy()
  const uploaded = await uploadFile(r.issue_key, file, { scope: scopeOf(r.id) })
  if (!uploaded || !stillMine()) return null
  if (!mediaKind(uploaded)) {
    // The server says by its bytes that it is something else.
    removeFile(uploaded.id)
    return refuse(notShown(file.name))
  }
  const now = useReplica.getState().view.requests[r.id]
  return now && now.state !== 'pending' ? refuse(tooLate(file.name)) : uploaded
}
