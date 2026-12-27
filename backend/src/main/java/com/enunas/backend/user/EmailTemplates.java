package com.enunas.backend.user;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders the transactional emails from {@code resources/email/}: one shared {@code layout.html}
 * (logo header + legal footer) wrapped around a per-email {@code templates/<name>.html}.
 *
 * <p>A template file is a header, a blank line, then the body rows. Header lines:
 * <ul>
 * <li>{@code title:}, {@code preheader:} and {@code footer:} (why the reader gets this mail), always
 * <li>{@code buttonText:} and {@code buttonPath:}, when the body has a {@code {{button}}}
 * <li>{@code contact:}, another sentence above the {@code {{signoff}}}
 * <li>{@code accountPath:}, where "Mein Konto" in the footer leads; {@code /account} without it, empty leaves the link out
 * </ul>
 * In the body a bare {@code <h1>} or {@code <p>} gets the style of the mail heading or body text.
 *
 * <p>{@code {{baseUrl}}} (the frontend origin) is always available; any other {@code {{key}}} is
 * replaced with the HTML-escaped value from {@code vars}, except a key ending in {@code Html}, which
 * is inserted as-is — for fragments built by the helpers below from already-escaped parts.
 * Substitution is one pass over the assembled document, so a value that contains {@code {{...}}}
 * (customer-entered text) is never re-interpreted. A key the template needs but the caller didn't
 * pass fails loudly instead of mailing a literal placeholder.
 */
@Component
public class EmailTemplates {

    private static final Pattern VAR = Pattern.compile("\\{\\{(\\w+)}}");
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final String ADDRESS = "info@enunas.com";
    private static final String ADDRESS_LINK = "<a class=\"t\" href=\"mailto:" + ADDRESS + "\" "
            + "style=\"color:#370E4D;text-decoration:underline\">" + ADDRESS + "</a>";
    private static final String CONTACT = "Fragen? Schreib uns an " + ADDRESS_LINK + " – wir melden uns innerhalb eines Werktags.";

    // Frontend origin for every link in the mails (order page, login, footer) — the same property
    // OrderLinks uses to build the order link, so all of them stay pointed at one frontend.
    @Value("${app.frontend.base-url}")
    private String frontendBaseUrl;

    public String render(String template, Map<String, String> vars) {
        String file = read("templates/" + template + ".html");
        int split = file.indexOf("\n\n");
        Map<String, String> header = new LinkedHashMap<>();
        for (String line : file.substring(0, split).split("\n")) {
            int colon = line.indexOf(':');
            header.put(line.substring(0, colon).strip(), line.substring(colon + 1).strip());
        }
        // Brand and admin templates set accountPath in their header; everyone else is a shopper.
        header.putIfAbsent("accountPath", "/account");
        header.putIfAbsent("contact", CONTACT);
        String doc = read("layout.html").replace("{{bodyHtml}}", file.substring(split + 2))
                .replace("{{button}}", read("button.html").strip())
                .replace("{{signoff}}", read("signoff.html").strip())
                .replace("{{accountLink}}", header.get("accountPath").isEmpty() ? "" : read("account-link.html").strip())
                .replace("<h1>", HEADING).replace("<p>", PARAGRAPH);
        for (var entry : header.entrySet()) {
            doc = doc.replace("{{" + entry.getKey() + "}}", entry.getValue());
        }
        Matcher m = VAR.matcher(doc);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String key = m.group(1);
            String value = key.equals("baseUrl") ? frontendBaseUrl : vars.get(key);
            if (value == null) {
                throw new IllegalStateException("Email template '" + template + "' needs variable '" + key + "'");
            }
            m.appendReplacement(out, Matcher.quoteReplacement(key.endsWith("Html") ? value : HtmlUtils.htmlEscape(value)));
        }
        return m.appendTail(out).toString();
    }

    // ---- Fragments for the repeated parts (item lists, label/value rows) ----

    // League Spartan and Cormorant Garamond are the shop's fonts; mails load no web fonts, so most
    // clients show the fallbacks. Every colour also has a class (t text, m muted, l line, s surface,
    // b button) that layout.html overrides in dark mode; class serif picks the serif in Outlook.
    // The Gmail app on the iPhone ignores that and inverts every colour in dark mode, but not images:
    // so a purple (or white) area that must stay is also a one-colour gradient. Light text on it needs
    // the wrappers gs and gd, which only Gmail styles ("u + .body") and which turn it light again.
    // Explain the HTML here, not in the HTML: comments there are sent to customers.
    private static final String SANS = "font-family:'League Spartan','Avenir Next','Helvetica Neue',Arial,sans-serif;";
    private static final String SERIF = "font-family:'Cormorant Garamond',Garamond,Baskerville,'Times New Roman',serif;";
    /** Every row and section starts with this hairline, so none is left over after the last one. */
    private static final String LINE = "border-top:1px solid #E8E8E8;";
    private static final String CELL =
            "padding:14px 0;" + LINE + SANS + "font-size:14px;mso-line-height-rule:exactly;line-height:20px;";
    private static final String BOLD_CELL =
            "padding:18px 0 4px;" + LINE + SANS + "mso-line-height-rule:exactly;line-height:26px;color:#0A0A0A;";
    private static final String ITEM_CELL = "padding:20px 0;" + LINE;
    private static final String HEADING = "<h1 class=\"t h1\" style=\"margin:0 0 20px;" + SERIF
            + "font-weight:normal;font-size:42px;mso-line-height-rule:exactly;line-height:46px;word-break:break-word;color:#0A0A0A\">";
    private static final String PARAGRAPH = "<p class=\"t\" style=\"margin:0;" + SANS
            + "font-size:15px;mso-line-height-rule:exactly;line-height:25px;word-break:break-word;color:#2D2D2D\">";

    /**
     * A label/value row of an info or summary table. Both arguments are plain text (escaped here).
     * {@code bold} is the closing row the reader looks for (total, payout, refund): larger.
     * The minimum widths keep a long brand name from squeezing the other column on a small phone.
     */
    public static String row(String label, String value, boolean bold) {
        String labelCell = bold ? "<td class=\"t l\" valign=\"top\" style=\"" + BOLD_CELL + "font-size:15px\">"
                : "<td class=\"m l\" valign=\"top\" style=\"" + CELL + "min-width:128px;word-break:break-word;color:#6B6B6B\">";
        String valueCell = bold ? "<td class=\"t l\" align=\"right\" valign=\"top\" style=\"" + BOLD_CELL + "padding-left:24px;font-size:20px\">"
                : "<td class=\"t l\" align=\"right\" valign=\"top\" style=\"" + CELL + "min-width:72px;padding-left:24px;word-break:break-word;color:#0A0A0A\">";
        return "<tr>" + labelCell + HtmlUtils.htmlEscape(label) + "</td>" + valueCell + HtmlUtils.htmlEscape(value) + "</td></tr>";
    }

    /** {@link #itemRow(String, String, String, String)} for an article without an image. */
    public static String itemRow(String name, String meta, String priceOrNull) {
        return itemRow(name, meta, priceOrNull, null);
    }

    /**
     * One article like a product card in the shop: 3:4 image left, then name, muted meta line and
     * price (null = no price). The image is a hosted https URL (the product's S3 image), not an
     * inline part; without one the text takes the full width.
     */
    public static String itemRow(String name, String meta, String priceOrNull, String imageUrl) {
        boolean hasImage = imageUrl != null && !imageUrl.isBlank();
        String cells = !hasImage ? "<td class=\"l\" colspan=\"2\" valign=\"top\" style=\"" + ITEM_CELL
                : "<td class=\"l\" width=\"1\" valign=\"top\" style=\"" + ITEM_CELL + "\">"
                + "<img src=\"" + HtmlUtils.htmlEscape(imageUrl) + "\" class=\"pi\" width=\"132\" alt=\"" + HtmlUtils.htmlEscape(name)
                + "\" style=\"display:block;width:132px;height:auto;border:0;background-color:#F5F5F0;" + SANS + "font-size:12px;color:#6B6B6B\"></td>"
                + "<td class=\"l pt\" valign=\"top\" style=\"" + ITEM_CELL + "padding-left:24px;";
        return "<tr>" + cells + "word-break:break-word\">"
                + "<p class=\"t serif\" style=\"margin:0 0 6px;" + SERIF + "font-size:22px;mso-line-height-rule:exactly;line-height:26px;color:#0A0A0A\">" + HtmlUtils.htmlEscape(name) + "</p>"
                + "<p class=\"m\" style=\"margin:0;" + SANS + "font-size:14px;mso-line-height-rule:exactly;line-height:21px;color:#6B6B6B\">" + HtmlUtils.htmlEscape(meta) + "</p>"
                + (priceOrNull == null ? "" : "<p class=\"t\" style=\"margin:10px 0 0;" + SANS + "font-size:16px;mso-line-height-rule:exactly;line-height:22px;color:#0A0A0A\">" + HtmlUtils.htmlEscape(priceOrNull) + "</p>")
                + "</td></tr>";
    }

    /** A full-width row of body text, for a sentence only some of the mails of a kind have. Links our address. */
    public static String paragraph(String text) {
        return "<tr><td class=\"px\" style=\"padding:0 40px 32px\">" + PARAGRAPH
                + HtmlUtils.htmlEscape(text).replace(ADDRESS, ADDRESS_LINK) + "</p></td></tr>";
    }

    /** {@link #paragraph} as a small grey note. */
    public static String note(String text) {
        return "<tr><td class=\"px\" style=\"padding:0px 40px 32px\"><p class=\"m\" style=\"margin:0;" + SANS
                + "font-size:14px;mso-line-height-rule:exactly;line-height:22px;color:#6B6B6B\">"
                + HtmlUtils.htmlEscape(text) + "</p></td></tr>";
    }

    /** A full-width labeled paragraph block (e.g. an address); newlines in {@code text} become line breaks. */
    public static String block(String label, String text) {
        return section(label, "<p class=\"t\" style=\"margin:0;" + SANS + "font-size:15px;mso-line-height-rule:exactly;line-height:25px;word-break:break-word;color:#0A0A0A\">"
                + HtmlUtils.htmlEscape(text.strip()).replace("\n", "<br>") + "</p>");
    }

    /** A labeled table of {@link #row}s; {@code rowsHtml} is inserted as-is. */
    public static String table(String label, String rowsHtml) {
        return section(label, "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\">" + rowsHtml + "</table>");
    }

    private static String section(String label, String contentHtml) {
        return "<tr><td class=\"px\" style=\"padding:0 40px 32px\"><table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr><td class=\"l\" style=\"padding:28px 0 0;" + LINE + "\"><p class=\"m\" style=\"margin:0 0 10px;" + SANS
                + "font-size:12px;mso-line-height-rule:exactly;line-height:18px;letter-spacing:2px;text-transform:uppercase;color:#6B6B6B\">"
                + HtmlUtils.htmlEscape(label) + "</p>" + contentHtml + "</td></tr></table></td></tr>";
    }

    // ---- Formatting ----

    /** {@code 1.890,00 €} — German grouping, symbol after the amount. */
    public static String money(BigDecimal amount, String currency) {
        String symbol = Currency.getInstance(currency).getSymbol(Locale.GERMANY);
        return String.format(Locale.GERMANY, "%,.2f", amount == null ? BigDecimal.ZERO : amount) + " " + symbol;
    }

    /** The day in Berlin of a stored UTC time, e.g. {@code 4. September 2026}. */
    public static String date(LocalDateTime utc) {
        return utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(BERLIN)
                .format(DateTimeFormatter.ofPattern("d. MMMM yyyy", Locale.GERMANY));
    }

    /** Today in Berlin, written like {@link #date}. */
    public static String today() {
        return date(LocalDateTime.now(ZoneOffset.UTC));
    }

    private static String read(String path) {
        return CACHE.computeIfAbsent(path, p -> {
            try (InputStream in = EmailTemplates.class.getResourceAsStream("/email/" + p)) {
                if (in == null) {
                    throw new IllegalStateException("Missing email resource: email/" + p);
                }
                return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
