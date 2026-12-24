package com.enunas.backend.user;

import org.springframework.web.util.HtmlUtils;

/**
 * The text version of a mail rendered by {@link EmailTemplates}, for clients and spam filters that
 * read no HTML. It relies on the markup of our own templates; it is not a general HTML converter.
 */
final class PlainText {

    private PlainText() {}

    static String of(String html) {
        String text = html.replaceAll("\\s+", " ")
                .replaceAll("<head>.*?</head>|<!--.*?-->|<div style=\"display:none.*?</div>", "")
                // The address is its own link text; every other link names its target. A linked image has no text.
                .replaceAll("<a [^>]*href=\"mailto:[^>]*>(.*?)</a>", "$1")
                .replaceAll("<a [^>]*>(?:<img [^>]*>)?</a>", "")
                .replaceAll("<a [^>]*href=\"([^\"]*)\"[^>]*>(.*?)(?:&nbsp;&rarr;)?</a>", "$2: $1\n")
                // Only the value of a label/value row is right-aligned.
                .replaceAll("</td><td [^>]*align=\"right\"[^>]*>", ": ")
                .replaceAll("</td>", " ")
                .replaceAll("</h1>|</h2>", "\n\n")
                .replaceAll("<br>|</p>|</tr>", "\n")
                .replaceAll("<[^>]+>", "");
        return HtmlUtils.htmlUnescape(text)
                .replaceAll("[ \\u00A0]*\n[ \\u00A0]*", "\n").replaceAll("\n{3,}", "\n\n").strip() + "\n";
    }
}
