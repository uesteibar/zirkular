package com.uesteibar.zirkular.ui.issue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomOwnerTest {

    @Test
    fun descriptionFocusedHidesCommentBarAndShowsDescriptionFormatting() {
        val owner = bottomOwnerFor(IssueFocus.Description)
        assertFalse(owner.showCommentBar)
        assertEquals(ActiveIssueEditor.Description, owner.formattingOwner)
    }

    @Test
    fun titleFocusedHidesCommentBar() {
        val owner = bottomOwnerFor(IssueFocus.Title)
        assertFalse(owner.showCommentBar)
        assertNull(owner.formattingOwner)
    }

    @Test
    fun titleFocusedResolvesToTitleOwnership() {
        val resolved = resolveIssueFocus(titleFocused = true)
        assertEquals(IssueFocus.Title, resolved)
        val owner = bottomOwnerFor(resolved)
        assertFalse(owner.showCommentBar)
        assertNull(owner.formattingOwner)
    }

    @Test
    fun inlineEntryFocusedHidesCommentBar() {
        val owner = bottomOwnerFor(IssueFocus.InlineEntry)
        assertFalse(owner.showCommentBar)
        assertNull(owner.formattingOwner)
    }

    @Test
    fun commentFocusedShowsCommentBarAndCommentFormatting() {
        val owner = bottomOwnerFor(IssueFocus.Comment)
        assertTrue(owner.showCommentBar)
        assertEquals(ActiveIssueEditor.Comment, owner.formattingOwner)
    }

    @Test
    fun nothingFocusedShowsCommentBarAtBottomWithoutFormatting() {
        val owner = bottomOwnerFor(IssueFocus.None)
        assertTrue(owner.showCommentBar)
        assertNull(owner.formattingOwner)
    }

    @Test
    fun pickerOpenHoldsPreviousFocusSoBehindBarDoesNotFlicker() {
        // Description was focused; picker's search field now holds focus, so live flags are all false.
        val resolved = resolveIssueFocus(
            descriptionFocused = false,
            commentFocused = false,
            heldWhilePickerOpen = IssueFocus.Description,
        )
        assertEquals(IssueFocus.Description, resolved)
        assertFalse(bottomOwnerFor(resolved).showCommentBar)
        assertEquals(ActiveIssueEditor.Description, bottomOwnerFor(resolved).formattingOwner)
    }

    @Test
    fun replyTappedWhileEditingDescriptionHandsOwnershipToComment() {
        val resolved = resolveIssueFocus(
            descriptionFocused = true,
            commentFocused = false,
            pendingCommentFocus = true,
        )
        assertEquals(IssueFocus.Comment, resolved)
        val owner = bottomOwnerFor(resolved)
        assertTrue(owner.showCommentBar)
        assertEquals(ActiveIssueEditor.Comment, owner.formattingOwner)
    }

    @Test
    fun focusSequenceDescriptionToCommentToOutside() {
        val onDesc = bottomOwnerFor(resolveIssueFocus(descriptionFocused = true))
        assertEquals(IssueBottomOwner(showCommentBar = false, formattingOwner = ActiveIssueEditor.Description), onDesc)

        val onComment = bottomOwnerFor(resolveIssueFocus(commentFocused = true))
        assertEquals(IssueBottomOwner(showCommentBar = true, formattingOwner = ActiveIssueEditor.Comment), onComment)

        val outside = bottomOwnerFor(resolveIssueFocus())
        assertEquals(IssueBottomOwner(showCommentBar = true, formattingOwner = null), outside)
    }
}
