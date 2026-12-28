package com.joetr.andy.mobile.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileTranscriptTextTest {
    @Test
    fun annotateMobileUserMessageLinksUrlsAndStylesHosts() {
        val text = "connect to #100.119.214.51 and open https://example.com/cat.png"
        val hostColor = Color(0xFFA78BFA)
        val annotated = annotateMobileUserMessage(text, setOf("100.119.214.51"), hostColor)
        assertEquals(text, annotated.text)
        val hostStart = text.indexOf("#100.119.214.51")
        assertTrue(annotated.spanStyles.any { it.start == hostStart && it.item.color == hostColor })
        val link = annotated.getLinkAnnotations(0, annotated.length).single()
        assertEquals(text.indexOf("https://"), link.start)
        assertEquals("https://example.com/cat.png", (link.item as LinkAnnotation.Url).url)
    }

    @Test
    fun annotateMobileUserMessageDimsMarkdownLinkChrome() {
        val text = "read [the docs](https://example.com/docs) now"
        val linkColor = Color.Blue
        val annotated = annotateMobileUserMessage(
            text = text,
            hostTokens = emptySet(),
            hostColor = Color.Unspecified,
            linkColor = linkColor,
        )
        assertEquals(text, annotated.text)
        val link = annotated.getLinkAnnotations(0, annotated.length).single()
        val labelStart = text.indexOf("the docs")
        assertEquals(labelStart, link.start)
        assertEquals("https://example.com/docs", (link.item as LinkAnnotation.Url).url)
        val dim = linkColor.copy(alpha = 0.55f)
        assertTrue(
            annotated.spanStyles.any {
                it.start == text.indexOf('[') && it.end == labelStart && it.item.color == dim
            },
        )
    }

    @Test
    fun annotateMobileUserMessageLeavesPlainTextUnchanged() {
        val text = "no links or hosts here"
        val annotated = annotateMobileUserMessage(text, emptySet(), Color.Unspecified)
        assertEquals(text, annotated.text)
        assertTrue(annotated.spanStyles.isEmpty())
        assertTrue(annotated.getLinkAnnotations(0, annotated.length).isEmpty())
    }
}
