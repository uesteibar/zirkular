package com.uesteibar.zirkular.ui.setup

import com.uesteibar.zirkular.ui.shell.GetStartedMark
import com.uesteibar.zirkular.ui.shell.Person
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = 75_000L

/** The cases that the web runs too: web/src/shell/setup/rules.test.ts. */
class SetUpRulesTest {
    private fun JsonObject.text(name: String): String? = this[name]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.flag(name: String): Boolean = getValue(name).jsonPrimitive.boolean
    private val JsonObject.board get() = Boards.of(getValue("board").jsonArray.map { it.jsonPrimitive.content })
    private fun wayOf(name: String?) = Way.entries.find { it.wire == name }

    private fun said(row: Row): Map<String, String> = listOfNotNull(
        "state" to row.state.name.lowercase(),
        "text" to row.text,
        row.detail?.let { "detail" to it },
        row.copy?.let { "copy" to it },
        row.opens?.let { "opens" to it.said },
    ).toMap()

    private val Opens.said: String
        get() = when (this) {
            Opens.Panel -> "panel"
            Opens.Board -> "board"
            is Opens.Request -> "request:$id"
            is Opens.Issue -> "issue:$id"
        }

    /** Every case of [name], with all that differ in one message. */
    private fun each(name: String, check: (JsonObject) -> Unit) {
        val cases = Boards.cases(name)
        assertTrue("no $name", cases.isNotEmpty())
        val wrong = cases.mapNotNull { case -> runCatching { check(case) }.exceptionOrNull()?.let { "${case.text("name")}: ${it.message}" } }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test
    fun `where the person is, and what the rows say`() = each("cases") { case ->
        val now = case["now"]?.jsonPrimitive?.long ?: NOW
        val s = read(case.board, Reader(Boards.reader, wayOf(case.text("way")), now, Boards.address))
        assertEquals(case.text("step"), at(s).wire)
        assertEquals(case.getValue("rows").jsonArray.map { row -> (row as JsonObject).mapValues { (it.value as JsonPrimitive).content } }, rows(s).map(::said))
        case.text("after")?.let { assertEquals(it, after(s)) }
    }

    @Test
    fun `the two moves of the app`() = each("moves") { case ->
        val way = wayOf(case.text("way") ?: Way.Agent.wire)
        val s = read(case.board, Reader(Boards.reader, way, NOW, Boards.address, held = case.text("held")))
        val step = step(s, Seen(case.text("last"), case.flag("folded")))
        assertEquals("fold", case.flag("fold"), step.fold)
        assertEquals("board", case.flag("opensBoard"), step.board)
    }

    @Test
    fun `who the steps are for`() = each("who") { case ->
        val mark = GetStartedMark.entries.find { it.wire == case.text("mark") }
        assertEquals(case.flag("set_up"), isSetUp(case.board, ForWhom(Person(Boards.reader, case.flag("owner")), case.flag("began"), mark)))
    }
}
