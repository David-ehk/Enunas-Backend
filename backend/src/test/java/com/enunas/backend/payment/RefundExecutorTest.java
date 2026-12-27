package com.enunas.backend.payment;

import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.exception.PaymentRetryLaterException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What an answer (or none) of the provider means. Only Rejected and RetryLater allow a claim to be released. */
class RefundExecutorTest {

    private final PaymentProvider provider = mock(PaymentProvider.class);
    private final RefundExecutor executor = new RefundExecutor(provider);

    private RefundExecutor.Result send() {
        return executor.send("tr_1", new BigDecimal("10.00"), "why", "claim-1", "claim-1-r2", Map.of("returnNumber", "RET-1"));
    }

    @Test
    void refundId_isSent_andTheClaimKeyIsAlwaysInTheMetadata() {
        when(provider.refundPayment(any())).thenReturn(new RefundResult("re_1"));

        assertThat(send()).isEqualTo(new RefundExecutor.Sent("re_1"));

        var sent = ArgumentCaptor.forClass(RefundCommand.class);
        verify(provider).refundPayment(sent.capture());
        assertThat(sent.getValue()).isEqualTo(new RefundCommand("tr_1", new BigDecimal("10.00"), "why", "claim-1-r2",
                Map.of("claimKey", "claim-1", "returnNumber", "RET-1")));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " "})
    void answerWithoutARefundId_isUnknown(String refundId) {
        when(provider.refundPayment(any())).thenReturn(new RefundResult(refundId));
        assertThat(send()).isInstanceOf(RefundExecutor.Unknown.class);
    }

    @Test
    void rateLimit_isRetryLater_althoughItIsAlsoARejection() {
        when(provider.refundPayment(any())).thenThrow(new PaymentRetryLaterException("429", null));
        assertThat(send()).isInstanceOf(RefundExecutor.RetryLater.class);
    }

    @Test
    void otherRejection_isRejected() {
        when(provider.refundPayment(any())).thenThrow(new PaymentRejectedException("422", null));
        assertThat(send()).isInstanceOf(RefundExecutor.Rejected.class);
    }

    @Test
    void everyOtherFailure_isUnknown() {
        when(provider.refundPayment(any())).thenThrow(new PaymentException("timeout"), new IllegalStateException("bug"));
        assertThat(send()).isInstanceOf(RefundExecutor.Unknown.class);
        assertThat(send()).isInstanceOf(RefundExecutor.Unknown.class);
    }

    @Test
    void error_isNotSwallowed() {
        when(provider.refundPayment(any())).thenThrow(new OutOfMemoryError());
        assertThatThrownBy(this::send).isInstanceOf(OutOfMemoryError.class);
    }
}
