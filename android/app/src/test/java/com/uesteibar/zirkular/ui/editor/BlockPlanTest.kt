package com.uesteibar.zirkular.ui.editor

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.graphics.Color
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import org.junit.Assert.assertEquals
import org.junit.Test

class BlockPlanTest {
    private val ana = Member(id = "m_1", kind = "human", name = "Ana", short = "ana", avatar = "A", role = "Member", createdAt = 0)
    private val project = Project(id = "p_1", key = "ZIR", name = "Zirkular", nextNumber = 1, createdAt = 0)
    private val issue = Issue(
        key = "ZIR-4",
        projectId = "p_1",
        number = 4,
        title = "Four",
        status = "todo",
        rank = "V",
        creatorId = "m_1",
        createdAt = 0,
        updatedAt = 0,
    )
    private val replica = Replica(
        members = mapOf(ana.id to ana),
        projects = mapOf(project.id to project),
        issues = mapOf(issue.key to issue),
    )

    @Test
    fun `marks before a chip shift its visual range`() {
        val plan = planBlock(BlockKind.Paragraph, "**bold** @{m_1}", replica)
        val slot = ATOM_SLOT.length
        assertEquals(
            listOf(ChipTarget(ChipTargetKind.Member, "m_1", start = 5, end = 5 + slot + 3)),
            plan.targets,
        )
        assertEquals("bold ${ATOM_SLOT}ana", drawn("**bold** @{m_1}", plan))
    }

    @Test
    fun `a mention label shorter or longer than its raw text still lands on the chip`() {
        val slot = ATOM_SLOT.length
        val shorter = planBlock(BlockKind.Paragraph, "x @{m_1} y", replica)
        assertEquals(listOf(ChipTarget(ChipTargetKind.Member, "m_1", start = 2, end = 2 + slot + 3)), shorter.targets)
        assertEquals("x ${ATOM_SLOT}ana y", drawn("x @{m_1} y", shorter))

        val longer = planBlock(BlockKind.Paragraph, "x @{p_1} y", replica)
        assertEquals(listOf(ChipTarget(ChipTargetKind.Project, "p_1", start = 2, end = 2 + slot + 8)), longer.targets)
        assertEquals("x ${ATOM_SLOT}Zirkular y", drawn("x @{p_1} y", longer))
    }

    @Test
    fun `two chips in a row each keep their own visual range`() {
        val raw = "@{m_1} @{p_1} ZIR-4"
        val plan = planBlock(BlockKind.Paragraph, raw, replica)
        val slot = ATOM_SLOT.length
        val memberEnd = slot + 3
        val projectStart = memberEnd + 1
        val projectEnd = projectStart + slot + 8
        val issueStart = projectEnd + 1
        assertEquals(
            listOf(
                ChipTarget(ChipTargetKind.Member, "m_1", start = 0, end = memberEnd),
                ChipTarget(ChipTargetKind.Project, "p_1", start = projectStart, end = projectEnd),
                ChipTarget(ChipTargetKind.Issue, "ZIR-4", start = issueStart, end = issueStart + 5),
            ),
            plan.targets,
        )
        assertEquals("${ATOM_SLOT}ana ${ATOM_SLOT}Zirkular ZIR-4", drawn(raw, plan))
    }

    @Test
    fun `a chip inside a mark sits at the start of the drawn text`() {
        val raw = "**@{m_1}**"
        val plan = planBlock(BlockKind.Paragraph, raw, replica)
        assertEquals(listOf(ChipTarget(ChipTargetKind.Member, "m_1", start = 0, end = ATOM_SLOT.length + 3)), plan.targets)
        assertEquals("${ATOM_SLOT}ana", drawn(raw, plan))
    }

    @Test
    fun `unknown keys and ids stay plain text and are not chips`() {
        assertEquals(emptyList<ChipTarget>(), planBlock(BlockKind.Paragraph, "ZIR-99 @{nobody} @{p_9}", replica).targets)
        val plan = planBlock(BlockKind.Paragraph, "ZIR-99 ZIR-4 @{nobody} @{m_1}", replica)
        assertEquals(
            listOf(
                ChipTarget(ChipTargetKind.Issue, "ZIR-4", start = 7, end = 12),
                ChipTarget(ChipTargetKind.Member, "m_1", start = 23, end = 23 + ATOM_SLOT.length + 3),
            ),
            plan.targets,
        )
        assertEquals("ZIR-99 ZIR-4 @{nobody} ${ATOM_SLOT}ana", drawn("ZIR-99 ZIR-4 @{nobody} @{m_1}", plan))
    }

    @Test
    fun `the atom slot is part of each mention label and its chip range`() {
        val member = planBlock(BlockKind.Paragraph, "@{m_1}", replica)
        assertEquals(ATOM_SLOT + "ana", member.edits.single().label)
        assertEquals(
            listOf(ChipTarget(ChipTargetKind.Member, "m_1", start = 0, end = ATOM_SLOT.length + 3)),
            member.targets,
        )
        val project = planBlock(BlockKind.Paragraph, "@{p_1}", replica)
        assertEquals(ATOM_SLOT + "Zirkular", project.edits.single().label)
        assertEquals(
            listOf(ChipTarget(ChipTargetKind.Project, "p_1", start = 0, end = ATOM_SLOT.length + 8)),
            project.targets,
        )
        val issue = planBlock(BlockKind.Paragraph, "ZIR-4", replica)
        assertEquals(emptyList<BlockEdit>(), issue.edits)
        assertEquals(listOf(ChipTarget(ChipTargetKind.Issue, "ZIR-4", start = 0, end = 5)), issue.targets)
    }

    @Test
    fun `a link is a target over its drawn label, after hidden marks and a mention`() {
        val raw = "**Ask** @{m_1} [the notes](https://example.com/notes) now"
        val plan = planBlock(BlockKind.Paragraph, raw, replica)
        val text = drawn(raw, plan)
        val link = plan.targets.single { it.kind == ChipTargetKind.Url }
        assertEquals("https://example.com/notes", link.value)
        assertEquals("the notes", text.substring(link.start, link.end))
    }

    @Test
    fun `a bare URL is a target without its closing punctuation`() {
        val raw = "@{m_1} see https://example.com/a."
        val plan = planBlock(BlockKind.Paragraph, raw, replica)
        val link = plan.targets.single { it.kind == ChipTargetKind.Url }
        assertEquals("https://example.com/a", link.value)
        assertEquals("https://example.com/a", drawn(raw, plan).substring(link.start, link.end))
    }

    @Test
    fun `a mention inside a link's label comes before the link, so a tap on it is the mention's`() {
        val raw = "[by @{m_1}](https://example.com)"
        val plan = planBlock(BlockKind.Paragraph, raw, replica)
        assertEquals(listOf(ChipTargetKind.Member, ChipTargetKind.Url), plan.targets.map { it.kind })
        val link = plan.targets.last()
        assertEquals("by ${ATOM_SLOT}ana", drawn(raw, plan).substring(link.start, link.end))
    }

    @Test
    fun `a relative link is not a target, so a tap on it edits`() {
        assertEquals(emptyList<ChipTarget>(), planBlock(BlockKind.Paragraph, "[home](/zirkular)", replica).targets)
    }

    @Test
    fun `code blocks draw no chips`() {
        assertEquals(BlockPlan.EMPTY, planBlock(BlockKind.Code, "ZIR-4 @{m_1}", replica))
    }

    @Test
    fun `a cell at rest draws what its field draws`() {
        val look = InlineLook(Color.Red, Color.Blue)
        for (raw in listOf("", "one", "**bold** @{m_1} and *it* `code` ZIR-4 ZIR-9 @{gone}", "[a **b** @{m_1}](https://example.com/a) https://example.com/b", "![x](file:f_1) y")) {
            val field = TextFieldState(LEAD + raw)
            field.edit { with(BlockOutput(BlockKind.Cell, look) { replica }) { transformOutput() } }
            val plan = planBlock(BlockKind.Cell, raw, replica)
            assertEquals(field.text.toString(), CELL_LEAD + plan.drawn(raw, look, replica).text)
        }
    }

    @Test
    fun `a cell at rest has the look of each form on its drawn letters`() {
        val raw = "a **b** `c` ZIR-4"
        val drawn = planBlock(BlockKind.Cell, raw, replica).drawn(raw, InlineLook(Color.Red, Color.Blue), replica)
        assertEquals(listOf("b", "c", "ZIR-4"), drawn.spanStyles.map { drawn.text.substring(it.start, it.end) })
    }

    @Test
    fun `a tap on a drawn letter is at that letter in the raw text`() {
        val raw = "a **b** @{m_1} c"
        val plan = planBlock(BlockKind.Cell, raw, replica)
        val shown = drawn(raw, plan)
        fun at(visual: Int) = plan.rawAt(visual)
        assertEquals(0, at(0))
        assertEquals("the end of the bold word", raw.indexOf("** @"), at(shown.indexOf("b") + 1))
        assertEquals("the first half of a chip", raw.indexOf("@{"), at(shown.indexOf(ATOM_SLOT) + 1))
        assertEquals("the second half of a chip", raw.indexOf(" c"), at(shown.indexOf("ana") + 2))
        assertEquals(raw.indexOf("c"), at(shown.indexOf("c")))
        assertEquals(raw.length, at(shown.length))
    }

    private fun drawn(raw: String, plan: BlockPlan): String {
        val text = StringBuilder(raw)
        for (e in plan.edits.sortedByDescending { it.start }) {
            text.replace(e.start, e.end, e.label.orEmpty())
        }
        return text.toString()
    }
}
