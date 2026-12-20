package com.enunas.backend.config;

import com.mollie.mollie.models.operations.GetRefundRequest;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class MollieConfigTest {

    @Test
    void aCallThatIsNeverAnswered_failsAfterTheTimeout() throws Exception {
        // Listens but never accepts: the connection opens, no answer ever comes.
        try (ServerSocket silent = new ServerSocket(0)) {
            var client = new MollieConfig("test_dummy", Duration.ofMillis(500)).builder()
                    .serverURL("http://localhost:" + silent.getLocalPort())
                    .build();
            var request = GetRefundRequest.builder().paymentId("tr_1").refundId("re_1").build();

            long start = System.nanoTime();
            assertTimeoutPreemptively(Duration.ofSeconds(10), () ->
                    assertThatThrownBy(() -> client.refunds().get().request(request).call())
                            .hasRootCauseInstanceOf(HttpTimeoutException.class));
            org.assertj.core.api.Assertions.assertThat(Duration.ofNanos(System.nanoTime() - start))
                    .isBetween(Duration.ofMillis(500), Duration.ofSeconds(5));
        }
    }
}
