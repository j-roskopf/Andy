package app.andy.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SelectReferencedSkillsTest {
    private val shipPr = AgentSkill("gh-ship-pr", "Ship a PR", "/skills/gh-ship-pr/SKILL.md")
    private val handoff = AgentSkill("andy-handoff", "Hand off", "/skills/andy-handoff/SKILL.md")
    private val internal = AgentSkill("internal-only", "Hidden", "/skills/internal/SKILL.md", userInvocable = false)

    @Test
    fun matchesStandaloneTokensOnly() {
        val available = listOf(shipPr, handoff)

        assertEquals(listOf(shipPr), selectReferencedSkills("/gh-ship-pr ship #42", available))
        assertEquals(listOf(shipPr, handoff), selectReferencedSkills("/andy-handoff /gh-ship-pr", available))
        assertEquals(listOf(shipPr), selectReferencedSkills("please\n/gh-ship-pr", available))
        assertTrue(selectReferencedSkills("ship /gh-ship-pr-extra", available).isEmpty())
        assertTrue(selectReferencedSkills("see docs/gh-ship-pr", available).isEmpty())
        assertTrue(selectReferencedSkills("", available).isEmpty())
    }

    @Test
    fun skipsNonUserInvocableSkills() {
        val available = listOf(internal, shipPr)

        assertEquals(emptyList(), selectReferencedSkills("/internal-only explain", available))
        assertEquals(listOf(shipPr), selectReferencedSkills("/internal-only /gh-ship-pr", available))
        assertFalse(internal.userInvocable)
        assertTrue(shipPr.userInvocable)
    }
}
