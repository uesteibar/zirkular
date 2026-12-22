package com.uesteibar.zirkular.ui.issue

import com.uesteibar.zirkular.ui.inbox.DiffOp
import com.uesteibar.zirkular.ui.inbox.DiffPiece
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class EditDiffTest {
    /** Shared with the web's `editDiff.test.ts`: both are held to the same cases. */
    private val cases = Json.parseToJsonElement(File("../parity/description-diff.json").readText())
        .jsonObject.getValue("cases").jsonArray.map { it.jsonObject }

    private fun piece(json: JsonElement): DiffPiece {
        val (op, text) = json.jsonArray.map { it.jsonPrimitive.content }
        return DiffPiece(DiffOp.entries.first { it.name.lowercase() == op }, text)
    }

    private fun row(json: JsonElement): DiffRow =
        if (json is JsonPrimitive) DiffRow.Gap else DiffRow.Hunk((json as JsonArray).map(::piece))

    /** [n] words no other call with another [tag] shares. */
    private fun words(tag: String, n: Int) = (0 until n).joinToString(" ") { "$tag$it" }

    @Test
    fun `each shared case gives the rows the web gives`() {
        for (case in cases) {
            fun text(key: String) = case.getValue(key).jsonPrimitive.content
            assertEquals(text("name"), case.getValue("rows").jsonArray.map(::row), editDiff(text("before"), text("after")))
        }
    }

    @Test
    fun `a rewrite too big for the word diff shows whole lines removed, then added`() {
        val before = words("old", 4000)
        val after = words("new", 4000)
        assertEquals(
            listOf(DiffRow.Hunk(listOf(DiffPiece(DiffOp.Del, before), DiffPiece(DiffOp.Same, "\n"), DiffPiece(DiffOp.Add, after)))),
            editDiff(before, after),
        )
    }

    @Test
    fun `the one changed line of a very long description is still found`() {
        val lines = List(5000) { "line $it" }
        val after = lines.mapIndexed { at, line -> if (at == 2500) "line changed" else line }
        assertEquals(
            listOf(
                DiffRow.Gap,
                DiffRow.Hunk(
                    listOf(
                        DiffPiece(DiffOp.Same, "line 2499\nline "),
                        DiffPiece(DiffOp.Del, "2500"),
                        DiffPiece(DiffOp.Add, "changed"),
                        DiffPiece(DiffOp.Same, "\nline 2501"),
                    ),
                ),
                DiffRow.Gap,
            ),
            editDiff(lines.joinToString("\n"), after.joinToString("\n")),
        )
    }
}
