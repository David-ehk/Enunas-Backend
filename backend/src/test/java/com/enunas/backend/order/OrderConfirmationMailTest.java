package com.enunas.backend.order;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OrderConfirmationMailTest {

    static final List<String> ATTACHMENTS = OrderConfirmationMail.ATTACHMENTS;

    /** Red on purpose until the owner's two PDFs are in: without them no customer gets an order mail. */
    @ParameterizedTest
    @FieldSource("ATTACHMENTS")
    void legalAttachmentsExist(String name) throws Exception {
        ClassPathResource pdf = new ClassPathResource("email/attachments/" + name);
        assertThat(pdf.exists()).as(name).isTrue();
        try (InputStream in = pdf.getInputStream()) {
            assertThat(new String(in.readNBytes(4), StandardCharsets.US_ASCII)).isEqualTo("%PDF");
        }
    }

    @Test
    void warrantyImageExists() {
        assertThat(new ClassPathResource("email/images/gesetzliche-gewaehrleistung.jpg").exists()).isTrue();
    }
}
