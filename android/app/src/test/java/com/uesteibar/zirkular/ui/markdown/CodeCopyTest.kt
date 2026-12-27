package com.uesteibar.zirkular.ui.markdown

import com.uesteibar.zirkular.ui.editor.BlockKind
import com.uesteibar.zirkular.ui.editor.EditorDoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeCopyTest {
    @Test
    fun `a tap on a code block copies the command exactly, without the fence or a trailing line break`() {
        val block = parseMarkdown("Run this:\n\n```sh\n  npm ci\nnpm test -- --watch\n\n```").filterIsInstance<Block.Pre>().single()
        assertEquals("  npm ci\nnpm test -- --watch", copiedCode(block))
    }

    @Test
    fun `the editor's code block copies what the reader's does`() {
        val source = "```sh\nnpm ci\n\n  npm test\n\n```"
        val written = EditorDoc.parse(source).blocks.single { it.kind == BlockKind.Code }
        val read = parseMarkdown(source).filterIsInstance<Block.Pre>().single()
        assertEquals(copiedCode(read), copiedCode(written.text))
        assertEquals("npm ci\n\n  npm test", copiedCode(written.text))
    }

    @Test
    fun `a text with many codes stays under the action limit that crashes TalkBack, and each action copies its own code`() {
        val codes = (1..40).map { "--flag-$it" }
        val copied = mutableListOf<String>()
        val actions = copyCodeActions(codes) { copied += it }
        assertTrue("Compose throws at 32 custom actions on one node", actions.size < 32)
        actions[2].action()
        assertEquals("Copy code: --flag-3", actions[2].label)
        assertEquals(listOf("--flag-3"), copied)
    }
}
