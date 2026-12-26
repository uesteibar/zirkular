package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.ui.shell.AppLink
import com.uesteibar.zirkular.ui.shell.LinkTarget
import org.junit.Assert.assertEquals
import org.junit.Test

private val made = Workspace(id = "w_1", slug = "acme", name = "Acme Freight")
private val refused = WriteResult.Refused("comment is too long", offline = false, code = "invalid")

class UnsentCommentTest {
    @Test
    fun `Open leads to the issue in the workspace the comment was written in`() {
        val link = AppLink("acme", LinkTarget.Issue("ACME-7"))
        assertEquals(link, unsentComment("ACME-7", refused, made, elsewhere = false).link)
        assertEquals(link, unsentComment("ACME-7", refused, made, elsewhere = true).link)
    }

    @Test
    fun `the message names the workspace only when it is not the one on screen`() {
        assertEquals(
            "Could not send your comment on ACME-7: comment is too long. Your text is kept",
            unsentComment("ACME-7", refused, made, elsewhere = false).message,
        )
        assertEquals(
            "Could not send your comment on ACME-7 in Acme Freight: comment is too long. Your text is kept",
            unsentComment("ACME-7", refused, made, elsewhere = true).message,
        )
    }
}
