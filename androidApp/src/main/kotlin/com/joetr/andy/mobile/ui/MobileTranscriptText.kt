package com.joetr.andy.mobile.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import app.andy.ui.components.findTextLinks
import app.andy.ui.theme.Cyan

/**
 * User-message body for the mobile transcript: `#host` chips plus clickable URLs and
 * `[label](url)` links, mirroring the desktop transcript bubble.
 */
fun annotateMobileUserMessage(
    text: String,
    hostTokens: Set<String>,
    hostColor: Color,
    linkColor: Color = Cyan,
): AnnotatedString {
    val base = annotateMobileHostTokens(text, hostTokens, hostColor)
    if (text.isEmpty()) return base
    val linkStyles = TextLinkStyles(
        style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
    )
    return buildAnnotatedString {
        append(base)
        findTextLinks(text).forEach { link ->
            addLink(
                LinkAnnotation.Url(url = link.url, styles = linkStyles),
                start = link.start,
                end = link.end,
            )
            val source = link.markdownRange ?: return@forEach
            val chromeStyle = SpanStyle(color = linkColor.copy(alpha = 0.55f))
            addStyle(chromeStyle, start = source.first, end = link.start)
            addStyle(chromeStyle, start = link.end, end = source.last + 1)
        }
    }
}
