import { useReplica } from '../replica/store'
import { preloadCommentBox } from './Composer'
import { preloadEditor } from './IssueEdit'

/**
 * Fetches the editors' code once the stream is up, so that an issue opened after the line has gone has them.
 * Never before: a browser remembers an import that failed, and the editor would be missing until a reload.
 */
export function keepEditors(): () => void {
  const fetchThem = ({ live }: { live: boolean }) => {
    if (!live) return
    preloadEditor()
    preloadCommentBox()
  }
  fetchThem(useReplica.getState())
  return useReplica.subscribe(fetchThem)
}
