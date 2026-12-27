package com.enunas.backend.payment;

import java.util.List;
import java.util.Map;

/**
 * Single abstraction over any payment gateway.
 * MolliePaymentService (prod) and MockPaymentService (mock-payments profile) both implement this.
 * The order services and MollieWebhookController depend only on this interface — never on a concrete impl.
 */
public interface PaymentProvider {

    PaymentResult createPayment(CreatePaymentCommand command);

    RefundResult refundPayment(RefundCommand command);

    PaymentDetails getPaymentDetails(String paymentId);

    RefundStatusResult getRefundStatus(String paymentId, String refundId);

    /** Every refund and chargeback on this payment that moves money; failed and canceled refunds excluded. */
    List<ProviderReversal> listReversals(String paymentId);

    /** Apple Pay merchant validation: returns the opaque merchant session for the given Apple validation URL. */
    Map<String, Object> requestApplePaySession(String validationUrl);
}
