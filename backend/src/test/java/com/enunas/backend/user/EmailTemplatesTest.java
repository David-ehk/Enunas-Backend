package com.enunas.backend.user;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Every wired template must render completely with the variables its listener passes: no leftover
 * {@code {{placeholder}}}, and every {@code cid:} image it references must exist as a resource
 * (a missing one would make the real send throw). Run with {@code -DemailPreviewDir=<dir>} to also
 * dump the rendered HTML for eyeballing in a browser.
 */
class EmailTemplatesTest {

    private final EmailTemplates templates = new EmailTemplates();

    EmailTemplatesTest() {
        ReflectionTestUtils.setField(templates, "frontendBaseUrl", "https://enunas.com");
    }

    private static final String ITEMS = EmailTemplates.itemRow("Tailored Wool Trench", "Schwarz · Größe M", "1.890,00 €")
            + EmailTemplates.itemRow("2× Selvedge Denim Jacket", "Indigo · Größe L", "840,00 €");
    private static final String SHIP_ITEMS = EmailTemplates.itemRow("Tailored Wool Trench", "Schwarz · Größe M", null);

    private Map<String, Map<String, String>> samples() {
        return Map.ofEntries(
                Map.entry("welcome", Map.of()),
                Map.entry("password-reset", Map.of("code", "483920")),
                Map.entry("email-verification", Map.of("code", "483920")),
                Map.entry("brand-pending-approval", Map.of()),
                Map.entry("brand-approved", Map.of()),
                Map.entry("account-erased", Map.of()),
                Map.entry("password-removed", Map.of()),
                Map.entry("discount-approved", Map.of("code", "ACME10")),
                Map.entry("discount-rejected", Map.of("code", "ACME10", "reason", "Bitte höchstens 10 %")),
                Map.entry("brand-verified-admin", Map.of("infoHtml",
                        EmailTemplates.row("E-Mail", "contact@streetlabel2.com", false)
                                + EmailTemplates.row("User-ID", "42", false)
                                + EmailTemplates.row("Verifiziert am", EmailTemplates.today(), false))),
                Map.entry("order-confirmation", Map.of(
                        "orderNumber", "ENU-2026-04812", "date", EmailTemplates.today(), "itemsHtml", ITEMS,
                        "summaryHtml", EmailTemplates.row("Zwischensumme", "2.730,00 €", false)
                                + EmailTemplates.row("Versand", "Kostenlos", false)
                                + EmailTemplates.row("Gesamt inkl. MwSt.", "2.730,00 €", true),
                        "extraHtml", EmailTemplates.block("Lieferadresse", "Lena Vogt\nTorstraße 44\n10119 Berlin"))),
                Map.entry("brand-new-order", Map.of(
                        "brandName", "StreetLabel", "orderNumber", "ENU-2026-04812",
                        "itemsHtml", EmailTemplates.itemRow("Tailored Wool Trench",
                                "Schwarz · Größe M · Menge 1 · Artikelnr. SL-TWT-M-BLK", "1.890,00 €",
                                "https://bucket.s3.eu-central-1.amazonaws.com/products/1/cover.jpg"),
                        "infoHtml", EmailTemplates.row("Deine Auszahlung", "1.606,50 €", true),
                        "addressHtml", EmailTemplates.block("Lieferadresse", "Lena Vogt\nTorstraße 44\n10119 Berlin"))),
                Map.entry("shipping-confirmation", Map.of(
                        "orderNumber", "ENU-2026-04812",
                        "introHtml", "Ein Teil deiner Bestellung ist unterwegs — die Artikel von <strong>StreetLabel</strong>. Bestellung <strong style=\"white-space:nowrap\">ENU-2026-04812</strong>.",
                        "infoHtml", EmailTemplates.row("Versanddienstleister", "DHL", false)
                                + EmailTemplates.row("Sendungsnummer", "00340434156809123456", false),
                        "itemsHtml", SHIP_ITEMS,
                        "moreParcelsHtml", EmailTemplates.note("Für jede Teilsendung erhältst du eine eigene E-Mail."))),
                Map.entry("withdrawal-shipped", Map.of(
                        "orderNumber", "ENU-2026-04812", "brand", "StreetLabel",
                        "infoHtml", EmailTemplates.row("Sendungsnummer", "00340434156809123456", false),
                        "itemsHtml", SHIP_ITEMS,
                        "addressHtml", EmailTemplates.block("Rücksendeadresse", "StreetLabel GmbH\nHauptstraße 1\n10115 Berlin"))),
                Map.entry("order-cancelled", Map.of(
                        "orderNumber", "ENU-2026-04812",
                        "infoHtml", EmailTemplates.row("Grund", "Artikel nicht mehr verfügbar", false)
                                + EmailTemplates.row("Erstattung", EmailTemplates.money(new BigDecimal("2310"), "EUR"), true),
                        "refundNoteHtml", EmailTemplates.paragraph("Wir erstatten den Betrag."))),
                Map.entry("items-cancelled-customer", Map.of(
                        "orderNumber", "ENU-2026-04812",
                        "itemsHtml", EmailTemplates.itemRow("Hoodie (Schwarz, M) × 1", "Marke: StreetLabel", null),
                        "infoHtml", EmailTemplates.row("Erstattung", "89,90 €", true))),
                Map.entry("items-cancelled-brand", Map.of(
                        "orderNumber", "ENU-2026-04812", "brandName", "StreetLabel",
                        "itemsHtml", EmailTemplates.itemRow("Hoodie (Schwarz, M) × 1", "Storniert", null))),
                Map.entry("bank-transfer-pending", Map.of("orderNumber", "ENU-2026-04812", "amount", "123,99 €")),
                Map.entry("order-expired", Map.of("orderNumber", "ENU-2026-04812")),
                Map.entry("refund-completed", Map.of(
                        "orderNumber", "ENU-2026-04812", "amount", "1.890,00 €",
                        "infoHtml", EmailTemplates.row("Retourennummer", "R-2026-0193", false)
                                + EmailTemplates.row("Marke", "StreetLabel", false)
                                + EmailTemplates.row("Erstatteter Betrag", "1.890,00 €", true))),
                Map.entry("return-approved", Map.of(
                        "orderNumber", "ENU-2026-04812", "brand", "StreetLabel",
                        "infoHtml", EmailTemplates.row("Marke", "StreetLabel", false)
                                + EmailTemplates.row("Retourennummer", "R-2026-0193", true),
                        "addressHtml", EmailTemplates.block("Rücksendeadresse", "StreetLabel GmbH\nHauptstraße 1\n10115 Berlin"))));
    }

    @Test
    void everyTemplateRendersCompletely() throws IOException {
        String previewDir = System.getProperty("emailPreviewDir");
        for (var sample : samples().entrySet()) {
            String html = templates.render(sample.getKey(), sample.getValue());

            assertThat(html).as(sample.getKey()).doesNotContain("{{").contains("<html");
            Matcher cid = Pattern.compile("src=\"cid:([^\"]+)\"").matcher(html);
            assertThat(cid.find()).as(sample.getKey() + " has the logo").isTrue();
            cid.reset();
            while (cid.find()) {
                assertThat(new ClassPathResource("email/images/" + cid.group(1)).exists())
                        .as(sample.getKey() + " image " + cid.group(1)).isTrue();
            }
            if (previewDir != null) {
                Files.createDirectories(Path.of(previewDir));
                Files.writeString(Path.of(previewDir, sample.getKey() + ".html"), html);
                Files.writeString(Path.of(previewDir, sample.getKey() + ".txt"), PlainText.of(html));
            }
        }
    }

    @Test
    void everyMailSaysInTheFooterWhyItWasSent() throws IOException {
        for (var sample : samples().entrySet()) {
            String file = new ClassPathResource("email/templates/" + sample.getKey() + ".html")
                    .getContentAsString(StandardCharsets.UTF_8);
            String reason = file.lines().filter(l -> l.startsWith("footer:")).findFirst().orElseThrow()
                    .substring("footer:".length()).trim();

            assertThat(reason).as(sample.getKey()).isNotEmpty();
            assertThat(templates.render(sample.getKey(), sample.getValue())).as(sample.getKey()).contains(reason);
        }
    }

    @Test
    void plainTextOfEveryMailHasNoMarkupLeft() {
        for (var sample : samples().entrySet()) {
            assertThat(PlainText.of(templates.render(sample.getKey(), sample.getValue()))).as(sample.getKey())
                    .contains("enunas.com/datenschutzerklaerung").doesNotContainPattern("[<>]|\\{\\{|&\\w+;|cid:|\u034F");
        }
    }

    @Test
    void everyLinkPointsAtAnExistingFrontendPage() {
        // Routes of the Next.js frontend; its paths are case-sensitive (/Impressum, not /impressum).
        Set<String> pages = Set.of("", "/account", "/datenschutzerklaerung", "/Impressum", "/neu",
                "/bekleidung/athleisure", "/dashboard/login", "/dashboard/vendor",
                "/account?bestellung=ENU-2026-04812");
        for (var sample : samples().entrySet()) {
            Matcher link = Pattern.compile("href=\"https://enunas\\.com([^\"]*)\"")
                    .matcher(templates.render(sample.getKey(), sample.getValue()));
            assertThat(link.results().map(r -> r.group(1))).as(sample.getKey())
                    .contains("/datenschutzerklaerung", "/Impressum").isSubsetOf(pages);
        }
    }

    @Test
    void accountLinkOpensTheLoginOfTheRecipient() {
        // Brands and admins sign in on the dashboard, shoppers on /account.
        Set<String> dashboard = Set.of("brand-approved", "brand-new-order", "items-cancelled-brand", "brand-pending-approval",
                "brand-verified-admin", "email-verification", "discount-approved", "discount-rejected");
        for (var sample : samples().entrySet()) {
            if (sample.getKey().equals("account-erased")) continue; // no account left, see the next test
            assertThat(templates.render(sample.getKey(), sample.getValue())).as(sample.getKey())
                    .containsPattern("https://enunas\\.com"
                            + (dashboard.contains(sample.getKey()) ? "/dashboard/login" : "/account")
                            + "\"[^>]*>Mein Konto<");
        }
    }

    @Test
    void deletedAccountIsNotLinked() {
        assertThat(templates.render("account-erased", Map.of()))
                .doesNotContain("Mein Konto", "/account", "/dashboard").contains(">Datenschutz<", ">Impressum<");
    }

    @Test
    void accountErased_namesNoFixedYears() {
        // The periods differ by document and have been changed by law, so the mail names the rule, not a number.
        assertThat(PlainText.of(templates.render("account-erased", Map.of())))
                .contains("solange das Gesetz es verlangt (§ 147 AO, § 257 HGB)").doesNotContain("zehn Jahre");
    }

    @Test
    void longWordsWrapInBodyText() {
        // A one-word brand name wider than a phone would otherwise widen the whole mail.
        String wraps = "<p [^>]*word-break:break-word[^>]*>";
        assertThat(templates.render("return-approved", samples().get("return-approved")))
                .containsPattern(wraps + "[^<]*<strong>StreetLabel");
        assertThat(EmailTemplates.block("Adresse", "StreetLabel")).containsPattern(wraps + "StreetLabel");
    }

    @Test
    void everyTemplateFileIsCoveredByASample() throws IOException {
        // A new template without a sample here would be untested — fail until one is added.
        try (var files = Files.list(new ClassPathResource("email/templates").getFile().toPath())) {
            assertThat(files.map(f -> f.getFileName().toString().replace(".html", "")))
                    .containsExactlyInAnyOrderElementsOf(samples().keySet());
        }
    }

    @Test
    void expiredOrderDoesNotNameADeadline() {
        // The mail also goes out for bank transfers, whose deadline is days, not 30 minutes.
        assertThat(templates.render("order-expired", samples().get("order-expired")))
                .contains("nicht rechtzeitig abgeschlossen").doesNotContain("30 Minuten");
    }

    @Test
    void darkTextIsReadableInDarkMode() {
        // The card turns black in dark mode, so every dark text needs a class that layout.html recolours.
        Pattern fixedDarkText = Pattern.compile(
                "<(?:h1|h2|p|a|td)\\b(?![^>]*class=\"(?:[^\"]* )?t[ \"])[^>]*[;\"]color:#(?:0A0A0A|2D2D2D)[^>]*>");
        for (var sample : samples().entrySet()) {
            assertThat(fixedDarkText.matcher(templates.render(sample.getKey(), sample.getValue())).results()
                    .map(MatchResult::group)).as(sample.getKey()).isEmpty();
        }
    }

    @Test
    void customersReceiveNoInternalComments() {
        // Outlook conditionals are the only comments that may be sent.
        Pattern comment = Pattern.compile("<!--(?!\\[if )|/\\*|TODO|ISS-\\d");
        for (var sample : samples().entrySet()) {
            assertThat(templates.render(sample.getKey(), sample.getValue())).as(sample.getKey())
                    .doesNotContainPattern(comment);
        }
    }

    @Test
    void templatesDoNotCarryTheirOwnButtonOrSignOff() throws IOException {
        // Both live once, in button.html and signoff.html, so no mail can be left behind in an old design.
        for (String name : samples().keySet()) {
            assertThat(new ClassPathResource("email/templates/" + name + ".html").getContentAsString(StandardCharsets.UTF_8))
                    .as(name).doesNotContain("class=\"b\"", "Viele Grüße");
        }
    }

    @Test
    void templatesDoNotStyleTheirOwnHeadingOrBodyText() throws IOException {
        for (String name : samples().keySet()) {
            assertThat(new ClassPathResource("email/templates/" + name + ".html").getContentAsString(StandardCharsets.UTF_8))
                    .as(name).doesNotContain("<h1 class=\"t h1\"", "font-size:15px;mso-line-height-rule:exactly;line-height:25px");
        }
    }

    @Test
    void logosNeedNoCropping() throws IOException {
        // Yahoo and AOL ignore object-fit: a logo cropped by CSS is stretched there. So the file has the
        // shape it is shown in, at double resolution, and fits a 320 px phone with 24 px margins.
        String html = templates.render("order-expired", samples().get("order-expired"));
        List<MatchResult> logos = Pattern.compile("<img [^>]*src=\"cid:(logo-[^\"]+)\" width=\"(\\d+)\" height=\"(\\d+)\"")
                .matcher(html).results().toList();
        assertThat(logos).extracting(m -> m.group(1)).containsExactly("logo-header.png", "logo-footer.png");
        for (MatchResult logo : logos) {
            BufferedImage file = ImageIO.read(new ClassPathResource("email/images/" + logo.group(1)).getInputStream());
            int width = Integer.parseInt(logo.group(2));
            assertThat(width).as(logo.group(1)).isEqualTo(file.getWidth() / 2).isLessThanOrEqualTo(272);
            assertThat(Integer.parseInt(logo.group(3))).as(logo.group(1)).isEqualTo(file.getHeight() / 2);
        }
    }

    @Test
    void plainValuesAreEscapedButCustomerTextCannotInjectPlaceholders() {
        String html = templates.render("return-approved", Map.of(
                "orderNumber", "{{baseUrl}}", "brand", "<script>x</script>", "infoHtml", "", "addressHtml", ""));

        assertThat(html).doesNotContain("<script>").contains("&lt;script&gt;")
                .contains("{{baseUrl}}"); // literal text, not re-substituted
    }

    @Test
    void fragmentsEscapeTheirText() {
        String evil = "<b>\"x\"</b>";
        String html = EmailTemplates.row(evil, evil, true) + EmailTemplates.row(evil, evil, false)
                + EmailTemplates.itemRow(evil, evil, evil, "https://x/\"><b>") + EmailTemplates.block(evil, evil);

        assertThat(html).doesNotContain("<b>").doesNotContain("\"x\"").contains("&lt;b&gt;&quot;x&quot;");
    }

    @Test
    void paragraphEscapesItsTextAndLinksOurAddress() {
        assertThat(EmailTemplates.paragraph("<b>Schreib uns an info@enunas.com</b>")).doesNotContain("<b>")
                .contains("&lt;b&gt;").containsPattern("<a [^>]*href=\"mailto:info@enunas\\.com\"[^>]*>info@enunas\\.com</a>");
    }

    @Test
    void missingVariableFailsLoudly() {
        assertThatThrownBy(() -> templates.render("password-reset", Map.of()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("code");
    }

    @Test
    void moneyUsesGermanFormat() {
        assertThat(EmailTemplates.money(new BigDecimal("1890"), "EUR")).isEqualTo("1.890,00 €");
    }
}
