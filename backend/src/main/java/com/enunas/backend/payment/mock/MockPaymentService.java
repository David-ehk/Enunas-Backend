package com.enunas.backend.payment.mock;

import com.enunas.backend.exception.PaymentDeclinedException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.payment.CheckoutPaymentMethod;
import com.enunas.backend.payment.CreatePaymentCommand;
import com.enunas.backend.payment.PaymentDetails;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.PaymentResult;
import com.enunas.backend.payment.PaymentStatus;
import com.enunas.backend.payment.RefundCommand;
import com.enunas.backend.payment.RefundResult;
import com.enunas.backend.payment.RefundStatusResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@Profile("mock-payments")
@RequiredArgsConstructor
public class MockPaymentService implements PaymentProvider {

    private final MockPaymentStore store;
    private final MockWebhookDispatcher webhookDispatcher;

    @Override
    public PaymentResult createPayment(CreatePaymentCommand command) {
        boolean applePay = command.method() == CheckoutPaymentMethod.APPLE_PAY;
        if (applePay && "decline".equals(command.applePayPaymentToken())) {
            throw new PaymentDeclinedException(PaymentDeclinedException.CUSTOMER_MESSAGE, null);
        }
        String id = "pay_mock_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        store.save(new MockPayment(id, command.amount()));
        webhookDispatcher.dispatchPaymentPaid(id);

        log.info("MockPaymentService: created payment id={} amount={} {}", id, command.amount(), command.currency());
        return new PaymentResult(id, applePay ? null : "http://localhost:3000/mock-checkout/" + id);
    }

    @Override
    public RefundResult refundPayment(RefundCommand command) {
        MockPayment payment = store.find(command.paymentId());
        if (payment == null) {
            throw new IllegalStateException("MockPaymentService: payment not found: " + command.paymentId());
        }

        // Atomic replay-or-mint: two genuinely concurrent callers with the same idempotency key must
        // never both mint a refund id. store.replayOrMint uses ConcurrentHashMap#computeIfAbsent, so
        // only ONE caller's supplier ever runs; `minted` tells us whether it was ours.
        boolean[] minted = {false};
        String key = command.idempotencyKey();
        String refundId = key == null
                ? "ref_mock_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                : store.replayOrMint(key, () -> {
                    minted[0] = true;
                    return "ref_mock_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
                });

        if (key != null && !minted[0]) {
            log.info("MockPaymentService: replaying refund {} for idempotency key {}", refundId, key);
            return new RefundResult(refundId);
        }

        store.recordRefund(refundId, command.paymentId(), command.amount());
        store.markRefunded(command.paymentId(), refundId);
        webhookDispatcher.dispatchRefundCreated(refundId, command.paymentId());

        log.info("MockPaymentService: refunded payment={} refundId={} amount={}",
                command.paymentId(), refundId, command.amount());
        return new RefundResult(refundId);
    }

    @Override
    public RefundStatusResult getRefundStatus(String paymentId, String refundId) {
        RefundStatusResult result = store.refundStatus(refundId);
        if (result == null) {
            throw new PaymentRejectedException("MockPaymentService: refund not found: " + refundId, null);
        }
        return result;
    }

    @Override
    public java.util.List<com.enunas.backend.payment.ProviderReversal> listReversals(String paymentId) {
        return store.reversals(paymentId);
    }

    @Override
    public Map<String, Object> requestApplePaySession(String validationUrl) {
        return Map.of("mock", true);
    }

    @Override
    public PaymentDetails getPaymentDetails(String paymentId) {
        MockPayment payment = store.find(paymentId);
        if (payment == null) {
            throw new IllegalStateException("MockPaymentService: payment not found: " + paymentId);
        }
        return new PaymentDetails(payment.getStatus() == PaymentStatus.PAID, payment.getAmount(), null);
    }
}
