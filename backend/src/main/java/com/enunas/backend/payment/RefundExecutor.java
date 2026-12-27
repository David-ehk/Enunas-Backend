package com.enunas.backend.payment;

import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.exception.PaymentRetryLaterException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/**
 * The only caller of {@link PaymentProvider#refundPayment}. It sends once and says what the answer means for
 * the caller's claim. It opens no transaction and knows no order: commit the claim first, call this without
 * a transaction, then finalize or release in a new one.
 */
@Component
@RequiredArgsConstructor
public class RefundExecutor {

    public sealed interface Result {}

    /** The refund exists. If recording it fails, the claim has to stay. */
    public record Sent(String refundId) implements Result {}

    /** Refused for good, nothing was created: release the claim. */
    public record Rejected(PaymentRejectedException cause) implements Result {}

    /** Rate limit, nothing was created: release the claim, the admin can try again. */
    public record RetryLater(PaymentRetryLaterException cause) implements Result {}

    /** The money may be out: keep the claim and never send again without asking the provider. */
    public record Unknown(RuntimeException cause) implements Result {}

    private final PaymentProvider paymentProvider;

    /** {@code claimKey} goes into the metadata, that is how the refund is recognised later as our own. */
    public Result send(String paymentId, BigDecimal amount, String description, String claimKey,
                       String idempotencyKey, Map<String, Object> extraMetadata) {
        Map<String, Object> metadata = new HashMap<>(extraMetadata);
        metadata.put("claimKey", claimKey);
        try {
            String refundId = paymentProvider.refundPayment(
                    new RefundCommand(paymentId, amount, description, idempotencyKey, metadata)).refundId();
            return refundId == null || refundId.isBlank()
                    ? new Unknown(new PaymentException("the provider returned no refund id")) : new Sent(refundId);
        } catch (PaymentRetryLaterException e) {   // extends the rejected type, so it comes first
            return new RetryLater(e);
        } catch (PaymentRejectedException e) {
            return new Rejected(e);
        } catch (RuntimeException e) {
            return new Unknown(e);
        }
    }
}
