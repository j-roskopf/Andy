package com.joetr.andy.mobile.ui

import androidx.compose.ui.graphics.Color
import com.joetr.andy.mobile.data.networkaccess.KnownHostDto
import app.andy.model.KnownHostSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileHostComposerTest {
    @Test
    fun findActiveHostTokenDetectsBareAndPrefixedHashTokens() {
        assertEquals(ActiveHostToken(0, 1, ""), findActiveHostToken("#"))
        assertEquals(ActiveHostToken(0, 6, "other"), findActiveHostToken("#other"))
        assertEquals(
            ActiveHostToken(11, 21, "otherHost"),
            findActiveHostToken("build X on #otherHost"),
        )
        assertNull(findActiveHostToken("foo#bar"))
        assertNull(findActiveHostToken("build X on #otherHost "))
    }

    @Test
    fun insertHostMentionReplacesActiveTokenAndAppendsSpace() {
        val bare = findActiveHostToken("#")!!
        assertEquals("#otherHost ", insertHostMention("#", bare, "otherHost"))

        val prefixed = findActiveHostToken("build X on #oth")!!
        assertEquals(
            "build X on #otherHost ",
            insertHostMention("build X on #oth", prefixed, "otherHost"),
        )
    }

    @Test
    fun knownHostDtoMapsMetadataAndSources() {
        val dto = KnownHostDto(
            token = "garden",
            displayName = "Garden",
            sshTarget = "ada@garden-box",
            address = "100.64.0.10",
            user = "ada",
            port = 2222,
            os = "linux",
            sources = listOf("SavedSsh", "Tailscale", "UnknownSource"),
        )
        val host = dto.toKnownHost()
        assertEquals("garden", host.token)
        assertEquals("Garden", host.displayName)
        assertEquals("ada@garden-box", host.sshTarget)
        assertEquals("100.64.0.10", host.address)
        assertEquals("ada", host.user)
        assertEquals(2222, host.port)
        assertEquals("linux", host.os)
        assertEquals(listOf(KnownHostSource.SavedSsh, KnownHostSource.Tailscale), host.sources)
    }

    @Test
    fun annotateMobileHostTokensStylesKnownHostsOnly() {
        val hostColor = Color(0xFFA78BFA)
        val text = "are you able to connect to #100.119.214.51? skip #42"
        val annotated = annotateMobileHostTokens(text, setOf("100.119.214.51"), hostColor)
        val start = text.indexOf("#100.119.214.51")
        val span = annotated.spanStyles.single { it.start == start }
        assertEquals(start + "#100.119.214.51".length, span.end)
        assertEquals(hostColor, span.item.color)
        assertTrue(span.item.background.alpha > 0f)
        assertTrue(annotated.spanStyles.none { it.start == text.indexOf("#42") })
    }
}
