package com.joetr.andy.mobile.ui

import com.joetr.andy.mobile.data.networkaccess.SlashCommandDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileSlashComposerTest {
    @Test
    fun findActiveSlashTokenDetectsBareAndPrefixedSlashTokens() {
        assertEquals(ActiveSlashToken(0, 1, ""), findActiveSlashToken("/"))
        assertEquals(ActiveSlashToken(0, 3, "gh"), findActiveSlashToken("/gh"))
        assertEquals(ActiveSlashToken(7, 15, "gh-ship"), findActiveSlashToken("please /gh-ship"))
        assertNull(findActiveSlashToken("path/to/file"))
        assertNull(findActiveSlashToken("/gh-ship-pr "))
    }

    @Test
    fun insertSlashCommandReplacesActiveTokenAndAppendsSpace() {
        val bare = findActiveSlashToken("/")!!
        assertEquals("/gh-ship-pr ", insertSlashCommand("/", bare, "gh-ship-pr"))

        val prefixed = findActiveSlashToken("please /gh")!!
        assertEquals("please /gh-ship-pr ", insertSlashCommand("please /gh", prefixed, "gh-ship-pr"))
    }

    @Test
    fun filterSlashCommandsKeepsAllItemsWhenTypingBareSlash() {
        val commands = (1..20).map { index ->
            SlashCommandDto(
                name = "cmd-$index",
                description = "Command $index",
                kind = "command",
            )
        } + SlashCommandDto(
            name = "gh-ship-pr",
            description = "Ship a pull request",
            kind = "skill",
        )

        val all = filterSlashCommands(commands, "")
        assertEquals(21, all.size)
        assertTrue(all.any { it.name == "gh-ship-pr" && it.isSkill })
    }

    @Test
    fun filterSlashCommandsRanksNamePrefixAheadOfDescriptionMatches() {
        val commands = listOf(
            SlashCommandDto("alpha", "Uses gh cli in background", kind = "command"),
            SlashCommandDto("ship-gh", "Contains gh in middle of name", kind = "skill"),
            SlashCommandDto("gh-ship-pr", "End-to-end GitHub PR shipping", kind = "skill"),
            SlashCommandDto("gh", "Exact match", kind = "command"),
            SlashCommandDto("unrelated", "Does something else", kind = "skill"),
        )

        assertEquals(
            listOf("gh", "gh-ship-pr", "ship-gh", "alpha"),
            filterSlashCommands(commands, "gh").map { it.name },
        )
        assertFalse(commands[0].isSkill)
        assertTrue(commands[2].isSkill)
    }
}
