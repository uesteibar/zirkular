package com.uesteibar.zirkular.ui.issue

/** Which input on the issue page currently owns focus (and the space above the keyboard). */
enum class IssueFocus { None, Title, Description, Comment, InlineEntry }

/** Which rich editor owns the formatting row above the keyboard. */
enum class ActiveIssueEditor { Description, Comment }

/**
 * Single-owner layout decision for the bottom area of the issue page:
 * - description or title (or an inline entry row) focused → comment bar hides; only the editor's
 *   formatting row sits above the keyboard (for the description);
 * - comment field focused → comment bar + comment's formatting row;
 * - nothing focused → comment bar back at the bottom, no formatting row.
 */
data class IssueBottomOwner(
    val showCommentBar: Boolean,
    val formattingOwner: ActiveIssueEditor?,
)

/**
 * Resolves the effective issue-page focus from live field focus states plus any [heldWhilePickerOpen]
 * owner so opening a searchable picker over the issue page never causes the bottom area behind it
 * to jump. When [pendingCommentFocus] is true (e.g. tapping Reply while editing the description),
 * ownership moves straight to [IssueFocus.Comment] so the comment bar mounts to receive focus.
 */
fun resolveIssueFocus(
    titleFocused: Boolean = false,
    descriptionFocused: Boolean = false,
    commentFocused: Boolean = false,
    inlineEntryFocused: Boolean = false,
    pendingCommentFocus: Boolean = false,
    heldWhilePickerOpen: IssueFocus? = null,
): IssueFocus {
    if (pendingCommentFocus) return IssueFocus.Comment
    val live = when {
        descriptionFocused -> IssueFocus.Description
        titleFocused -> IssueFocus.Title
        commentFocused -> IssueFocus.Comment
        inlineEntryFocused -> IssueFocus.InlineEntry
        else -> IssueFocus.None
    }
    return if (live == IssueFocus.None && heldWhilePickerOpen != null) heldWhilePickerOpen else live
}

/** Maps a resolved [IssueFocus] to the single owner of the bottom area above the keyboard. */
fun bottomOwnerFor(focus: IssueFocus): IssueBottomOwner = when (focus) {
    IssueFocus.Description -> IssueBottomOwner(showCommentBar = false, formattingOwner = ActiveIssueEditor.Description)
    IssueFocus.Title -> IssueBottomOwner(showCommentBar = false, formattingOwner = null)
    IssueFocus.InlineEntry -> IssueBottomOwner(showCommentBar = false, formattingOwner = null)
    IssueFocus.Comment -> IssueBottomOwner(showCommentBar = true, formattingOwner = ActiveIssueEditor.Comment)
    IssueFocus.None -> IssueBottomOwner(showCommentBar = true, formattingOwner = null)
}
