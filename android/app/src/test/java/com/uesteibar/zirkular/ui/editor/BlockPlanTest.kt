package com.uesteibar.zirkular.ui.editor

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
        assertEquals(
            listOf(ChipTarget(ChipTargetKind.Member, "m_1", start = 5, end = 9)),
            plan.targets,
        )
        assertEquals("bold @ana", drawn("**bold** @{m_1}", plan))
    }

    @Test
    fun `a mention label shorter or longer than its raw text still lands on the chip`() {
        val shorter = planBlock(BlockKind.Paragraph, "x @{m_1} y", replica)
        assertEquals(listOf(ChipTarget(ChipTargetKind.Member, "m_1", start = 2, end = 6)), shorter.targets)
        assertEquals("x @ana y", drawn("x @{m_1} y", shorter))

        val longer = planBlock(BlockKind.Paragraph, "x @{p_1} y", replica)
        assertEquals(listOf(ChipTarget(ChipTargetKind.Project, "p_1", start = 2, end = 10)), longer.targets)
        assertEquals("x Zirkular y", drawn("x @{p_1} y", longer))
    }

    @Test
    fun `two chips in a row each keep their own visual range`() {
        val raw = "@{m_1} @{p_1} ZIR-4"
        val plan = planBlock(BlockKind.Paragraph, raw, replica)
        assertEquals(
            listOf(
                ChipTarget(ChipTargetKind.Member, "m_1", start = 0, end = 4),
                ChipTarget(ChipTargetKind.Project, "p_1", start = 5, end = 13),
                ChipTarget(ChipTargetKind.Issue, "ZIR-4", start = 14, end = 19),
            ),
            plan.targets,
        )
        assertEquals("@ana Zirkular ZIR-4", drawn(raw, plan))
    }

    @Test
    fun `a chip inside a mark sits at the start of the drawn text`() {
        val raw = "**@{m_1}**"
        val plan = planBlock(BlockKind.Paragraph, raw, replica)
        assertEquals(listOf(ChipTarget(ChipTargetKind.Member, "m_1", start = 0, end = 4)), plan.targets)
        assertEquals("@ana", drawn(raw, plan))
    }

    @Test
    fun `unknown keys and ids stay plain text and are not chips`() {
        assertEquals(emptyList<ChipTarget>(), planBlock(BlockKind.Paragraph, "ZIR-99 @{nobody} @{p_9}", replica).targets)
        val plan = planBlock(BlockKind.Paragraph, "ZIR-99 ZIR-4 @{nobody} @{m_1}", replica)
        assertEquals(
            listOf(
                ChipTarget(ChipTargetKind.Issue, "ZIR-4", start = 7, end = 12),
                ChipTarget(ChipTargetKind.Member, "m_1", start = 23, end = 27),
            ),
            plan.targets,
        )
        assertEquals("ZIR-99 ZIR-4 @{nobody} @ana", drawn("ZIR-99 ZIR-4 @{nobody} @{m_1}", plan))
    }

    @Test
    fun `code blocks draw no chips`() {
        assertEquals(BlockPlan.EMPTY, planBlock(BlockKind.Code, "ZIR-4 @{m_1}", replica))
    }

    private fun drawn(raw: String, plan: BlockPlan): String {
        val text = StringBuilder(raw)
        for (e in plan.edits.sortedByDescending { it.start }) {
            text.replace(e.start, e.end, e.label.orEmpty())
        }
        return text.toString()
    }
}
