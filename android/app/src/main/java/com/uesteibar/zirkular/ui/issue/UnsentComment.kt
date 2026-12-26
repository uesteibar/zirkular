package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.drafts.TEXT_KEPT
import com.uesteibar.zirkular.ui.drafts.notSent
import com.uesteibar.zirkular.ui.shell.AppLink
import com.uesteibar.zirkular.ui.shell.LinkTarget

/** The toast of a comment that did not go after its page was left: what it says, and where its Open leads. */
class UnsentComment(val message: String, val link: AppLink)

/**
 * The link names the workspace the comment was written in, so it still leads there after a switch, when the pages
 * that were up then are gone (`web/src/views/unsent.ts`).
 */
fun unsentComment(key: String, refused: WriteResult.Refused, made: Workspace?, elsewhere: Boolean): UnsentComment {
    val where = made?.name?.takeIf { elsewhere }?.let { " in $it" }.orEmpty()
    return UnsentComment(notSent("your comment on $key$where", refused, TEXT_KEPT), AppLink(made?.slug, LinkTarget.Issue(key)))
}
