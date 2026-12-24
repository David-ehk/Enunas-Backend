package com.enunas.backend.payment.mock;

import com.enunas.backend.payment.PaymentStatus;
import com.enunas.backend.payment.ProviderReversal;
import com.enunas.backend.payment.RefundStatusResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.stream.Stream;

@Slf4j
@Component
@Profile("mock-payments")
public class MockPaymentStore {

    private final ConcurrentHashMap<String, MockPayment> payments = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> refundIdsByKey = new ConcurrentHashMap<>();

    private final ConcurrentHashMap<String, RefundStatusResult> refunds = new ConcurrentHashMap<>();
    private volatile RefundStatusResult.Status nextRefundStatus;

    /** Test hook: the next created refund gets this status instead of REFUNDED (consumed once). */
    public void forceNextRefundStatus(RefundStatusResult.Status status) {
        nextRefundStatus = status;
    }

    public void setRefundStatus(String refundId, RefundStatusResult.Status status) {
        refunds.computeIfPresent(refundId, (id, r) -> new RefundStatusResult(status, r.amount(), r.paymentId()));
    }

    /** Null if unknown. */
    public RefundStatusResult refundStatus(String refundId) {
        return refunds.get(refundId);
    }

    void recordRefund(String refundId, String paymentId, BigDecimal amount) {
        RefundStatusResult.Status forced = nextRefundStatus;
        nextRefundStatus = null;
        refunds.put(refundId, new RefundStatusResult(
                forced != null ? forced : RefundStatusResult.Status.REFUNDED, amount, paymentId));
    }

    private final List<Map.Entry<String, ProviderReversal>> externalReversals = new CopyOnWriteArrayList<>();

    /** Test hook: a refund made in the provider's own dashboard. */
    public void addExternalRefund(String paymentId, String refundId, BigDecimal amount) {
        externalReversals.add(Map.entry(paymentId, new ProviderReversal(ProviderReversal.Type.REFUND, refundId, amount)));
    }

    /** Test hook: a chargeback raised by the customer's bank. */
    public void addChargeback(String paymentId, String chargebackId, BigDecimal amount) {
        externalReversals.add(Map.entry(paymentId, new ProviderReversal(ProviderReversal.Type.CHARGEBACK, chargebackId, amount)));
    }

    /** The app's own refunds plus the externally made ones, as the real provider would list them. */
    List<ProviderReversal> reversals(String paymentId) {
        Stream<ProviderReversal> own = refunds.entrySet().stream()
                .filter(e -> e.getValue().paymentId().equals(paymentId) && !e.getValue().isFinalFailure())
                .map(e -> new ProviderReversal(ProviderReversal.Type.REFUND, e.getKey(), e.getValue().amount()));
        return Stream.concat(own, externalReversals.stream()
                .filter(e -> e.getKey().equals(paymentId))
                .map(Map.Entry::getValue)).toList();
    }

    /**
     * Atomically replays the refundId already stored for {@code key}, or mints and stores a new one
     * via {@code mint} when none exists yet. A separate get-then-put (a lookup call followed by a
     * store call) is a race: two genuinely concurrent callers can both see no existing key and each
     * mint their own id. {@link ConcurrentHashMap#computeIfAbsent} makes the check-and-set a single
     * atomic operation, so only one caller ever mints.
     */
    public String replayOrMint(String key, Supplier<String> mint) {
        return refundIdsByKey.computeIfAbsent(key, k -> mint.get());
    }

    /** Clears all mock provider state. Tests truncate the DB with RESTART IDENTITY, so without this
     *  an order id — and therefore an idempotency key — recurs in the next test and collides. */
    public void reset() {
        payments.clear();
        refundIdsByKey.clear();
        refunds.clear();
        externalReversals.clear();
        nextRefundStatus = null;
    }

    public void save(MockPayment payment) {
        payments.put(payment.getId(), payment);
    }

    /** Test hook: what the provider answers from now on, in Mollie's words; {@code method} may be null. */
    public void setProviderState(String id, String providerStatus, String method) {
        MockPayment p = payments.get(id);
        p.setProviderStatus(providerStatus);
        p.setMethod(method);
    }

    public MockPayment find(String id) {
        return payments.get(id);
    }

    public void markPaid(String id) {
        MockPayment p = payments.get(id);
        if (p != null) {
            p.setStatus(PaymentStatus.PAID);
            p.setProviderStatus("paid");
        } else {
            log.warn("MockPaymentStore.markPaid: no payment for id={}", id);
        }
    }

    public void markRefunded(String id, String refundId) {
        MockPayment p = payments.get(id);
        if (p != null) {
            p.setStatus(PaymentStatus.REFUNDED);
            p.setRefundId(refundId);
        } else {
            log.warn("MockPaymentStore.markRefunded: no payment for id={}", id);
        }
    }
}
