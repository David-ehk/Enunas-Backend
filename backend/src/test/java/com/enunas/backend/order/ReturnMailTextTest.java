package com.enunas.backend.order;

import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** The mails about a return say what the terms say: Enunas is the seller, and a withdrawal needs no approval. */
class ReturnMailTextTest {

    private final EmailService emailService = mock(EmailService.class);
    private final EmailTemplates templates = new EmailTemplates();

    ReturnMailTextTest() {
        ReflectionTestUtils.setField(templates, "frontendBaseUrl", "https://enunas.com");
    }

    @Test
    void returnApproved_doesNotSayApproved() {
        assertThat(returnApproved("BrandA")).contains("Rücksendeadresse von BrandA für Bestellung N-1",
                        "So sendest du deine Artikel zurück.",
                        "Hierhin sendest du die Artikel von BrandA aus Bestellung N-1.")
                .doesNotContainIgnoringCase("genehmigt");
    }

    @Test
    void missingBrandName_isNeverCalledSeller() {
        assertThat(returnApproved(null)).contains("Rücksendeadresse von der Marke für Bestellung N-1")
                .doesNotContain("Verkäufer");

        new RefundCompletedEmailListener(emailService, templates).onRefundCompleted(
                new RefundCompletedEvent("refund@b.de", "N-1", "R-1", null, BigDecimal.TEN, "EUR"));
        assertThat(mailTo("refund@b.de")).contains("der Marke").doesNotContain("Verkäufer");
    }

    private String returnApproved(String brand) {
        new ReturnApprovedEmailListener(emailService, templates).onReturnApproved(
                new ReturnApprovedEvent("return@b.de", "N-1", "R-1", brand, "Lagerweg 2"));
        return mailTo("return@b.de");
    }

    /** Subject and text of the one mail to that address, without the HTML escapes. */
    private String mailTo(String to) {
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendHtmlEmail(eq(to), subject.capture(), html.capture());
        return subject.getValue() + "\n" + HtmlUtils.htmlUnescape(html.getValue());
    }
}
