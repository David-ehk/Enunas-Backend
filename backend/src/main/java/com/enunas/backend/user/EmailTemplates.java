package com.enunas.backend.user;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Currency;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders the transactional emails from {@code resources/email/}: one shared {@code layout.html}
 * (logo header + legal footer) wrapped around a per-email {@code templates/<name>.html}.
 *
 * <p>A template file starts with {@code title:}, {@code preheader:} and {@code footer:} lines, a
 * blank line, then its body rows. {@code {{baseUrl}}} (the frontend origin) is always available;
 * any other {@code {{key}}} is replaced with the HTML-escaped value from {@code vars}, except a key
 * ending in {@code Html}, which is inserted as-is — for fragments built by the helpers below from
 * already-escaped parts. Substitution is one pass over the assembled document, so a value that
 * contains {@code {{...}}} (customer-entered text) is never re-interpreted. A key the template
 * needs but the caller didn't pass fails loudly instead of mailing a literal placeholder.
 */
@Component
public class EmailTemplates {

    private static final Pattern VAR = Pattern.compile("\\{\\{(\\w+)}}");
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    // Frontend origin for every link in the mails (order page, login, footer) — the same property
    // OrderLinks uses to build the order link, so all of them stay pointed at one frontend.
    @Value("${app.frontend.base-url}")
    private String frontendBaseUrl;

    public String render(String template, Map<String, String> vars) {
        String file = read("templates/" + template + ".html");
        int split = file.indexOf("\n\n");
        String doc = read("layout.html").replace("{{bodyHtml}}", file.substring(split + 2));
        for (String line : file.substring(0, split).split("\n")) {
            int colon = line.indexOf(':');
            String key = line.substring(0, colon).strip();
            doc = doc.replace("{{" + (key.equals("footer") ? "footerNote" : key) + "}}", line.substring(colon + 1).strip());
        }
        // Brand and admin templates set accountPath in their header; everyone else is a shopper.
        doc = doc.replace("{{accountPath}}", "/account");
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

    private static final String CELL =
            "padding:12px 0;border-bottom:1px solid #EEECE8;font-family:Arial,Helvetica,sans-serif;font-size:14px;line-height:20px;";

    /** A label/value row of an info or summary table. Both arguments are plain text (escaped here). */
    public static String row(String label, String value, boolean bold) {
        return "<tr><td style=\"" + CELL + "color:#6B6B6B\">" + HtmlUtils.htmlEscape(label)
                + "</td><td align=\"right\" style=\"" + CELL + "color:#0A0A0A;" + (bold ? "font-weight:bold" : "")
                + "\">" + HtmlUtils.htmlEscape(value) + "</td></tr>";
    }

    /** One article row: name + muted meta line, and a right-aligned price (null = empty price cell). */
    public static String itemRow(String name, String meta, String priceOrNull) {
        return "<tr><td valign=\"top\" style=\"padding:16px 0;border-bottom:1px solid #EEECE8;font-family:Arial,Helvetica,sans-serif;font-size:14px;line-height:20px;color:#0A0A0A\">"
                + "<strong>" + HtmlUtils.htmlEscape(name) + "</strong><br><span style=\"color:#6B6B6B\">" + HtmlUtils.htmlEscape(meta) + "</span></td>"
                + "<td align=\"right\" valign=\"top\" style=\"padding:16px 0;border-bottom:1px solid #EEECE8;font-family:Arial,Helvetica,sans-serif;font-size:14px;line-height:20px;color:#0A0A0A;white-space:nowrap\">"
                + (priceOrNull == null ? "" : HtmlUtils.htmlEscape(priceOrNull)) + "</td></tr>";
    }

    /**
     * {@link #itemRow} with an 80×100 product thumbnail on the left. The image is a hosted https URL
     * (the product's S3 image), not an inline part; {@code imageUrl == null} gives the plain row.
     */
    public static String itemRow(String name, String meta, String price, String imageUrl) {
        if (imageUrl == null || imageUrl.isBlank()) {
            return itemRow(name, meta, price);
        }
        return "<tr><td width=\"80\" valign=\"top\" style=\"padding:16px 16px 16px 0;border-bottom:1px solid #EEECE8\">"
                + "<img src=\"" + HtmlUtils.htmlEscape(imageUrl) + "\" width=\"80\" height=\"100\" alt=\"" + HtmlUtils.htmlEscape(name)
                + "\" style=\"display:block;width:80px;height:100px;object-fit:cover;border:0;background-color:#E6E4DF\"></td>"
                + itemRow(name, meta, price).substring(4);
    }

    /** A full-width labeled paragraph block (e.g. an address); newlines in {@code text} become line breaks. */
    public static String block(String label, String text) {
        return "<tr><td class=\"px\" style=\"padding:0 40px 28px\"><p style=\"margin:0 0 6px;font-family:Arial,Helvetica,sans-serif;font-size:12px;font-weight:bold;letter-spacing:1px;text-transform:uppercase;color:#6B6B6B\">"
                + HtmlUtils.htmlEscape(label) + "</p><p style=\"margin:0;font-family:Arial,Helvetica,sans-serif;font-size:14px;line-height:21px;color:#2D2D2D\">"
                + HtmlUtils.htmlEscape(text.strip()).replace("\n", "<br>") + "</p></td></tr>";
    }

    // ---- Formatting ----

    /** {@code 1.890,00 €} — German grouping, symbol after the amount. */
    public static String money(BigDecimal amount, String currency) {
        String symbol = Currency.getInstance(currency).getSymbol(Locale.GERMANY);
        return String.format(Locale.GERMANY, "%,.2f", amount == null ? BigDecimal.ZERO : amount) + " " + symbol;
    }

    /** Today in Berlin, e.g. {@code 4. September 2026}. */
    public static String today() {
        return LocalDate.now(BERLIN).format(DateTimeFormatter.ofPattern("d. MMMM yyyy", Locale.GERMANY));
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
