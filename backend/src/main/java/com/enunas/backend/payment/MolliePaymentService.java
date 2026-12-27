package com.enunas.backend.payment;

import com.enunas.backend.exception.PaymentDeclinedException;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.exception.PaymentRetryLaterException;
import com.mollie.mollie.Client;
import com.mollie.mollie.models.components.Amount;
import com.mollie.mollie.models.components.ListEntityRefundStatus;
import com.mollie.mollie.models.operations.ListChargebacksRequest;
import com.mollie.mollie.models.operations.ListRefundsRequest;
import com.mollie.mollie.models.components.Metadata;
import com.mollie.mollie.models.components.Method;
import com.mollie.mollie.models.components.PaymentDetailsWalletResponse;
import com.mollie.mollie.models.components.PaymentRequestMethod;
import com.mollie.mollie.models.components.PaymentRequest;
import com.mollie.mollie.models.components.PaymentResponseStatus;
import com.mollie.mollie.models.components.RefundRequest;
import com.mollie.mollie.models.errors.ClientError;
import com.mollie.mollie.models.operations.CreatePaymentResponse;
import com.mollie.mollie.models.operations.CreateRefundResponse;
import com.mollie.mollie.models.operations.GetPaymentRequest;
import com.mollie.mollie.models.operations.GetPaymentResponse;
import com.mollie.mollie.models.operations.GetRefundRequest;
import com.mollie.mollie.models.operations.RequestApplePayPaymentSessionRequestBody;
import com.mollie.mollie.utils.RetryConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

@Slf4j
@Service
@Profile("!mock-payments")
@RequiredArgsConstructor
public class MolliePaymentService implements PaymentProvider {

    private final Client mollieClient;

    @Value("${mollie.apple-pay.domain:}")
    private String appleDomain;

    @Value("${mollie.webhook.url}")
    private String webhookUrl;

    @Override
    public PaymentResult createPayment(CreatePaymentCommand command) {
        try {
            var builder = PaymentRequest.builder()
                    .amount(Amount.builder()
                            .currency(command.currency())
                            .value(command.amount().toPlainString())
                            .build())
                    .description(command.description())
                    .redirectUrl(command.redirectUrl())
                    .webhookUrl(webhookUrl)
                    // Lets the webhook find the order when the answer to this call is lost.
                    .metadata(Metadata.of(Map.<String, Object>of("orderNumber", command.orderNumber())));
            Method method = switch (command.method()) {
                case HOSTED -> null; // Mollie's page offers the choice
                case APPLE_PAY -> Method.APPLEPAY;
                case PAYPAL -> Method.PAYPAL;
            };
            if (method != null) {
                builder.method(PaymentRequestMethod.of(method));
            }
            if (command.applePayPaymentToken() != null) {
                builder.applePayPaymentToken(command.applePayPaymentToken());
            }
            PaymentRequest request = builder.build();

            var call = mollieClient.payments().create().paymentRequest(request);
            if (command.method() == CheckoutPaymentMethod.APPLE_PAY) {
                // The SDK retries a 5xx as a NEW payment (fresh idempotency key). The first attempt may
                // have charged the card, and the retry's 4xx would then report it as declined.
                call = call.retryConfig(RetryConfig.noRetries());
            }
            CreatePaymentResponse response = call.call();

            var payment = response.paymentResponse()
                    .orElseThrow(() -> new PaymentException("Mollie returned no payment response"));

            if (command.method() == CheckoutPaymentMethod.APPLE_PAY) {
                // Wallet payments settle inline: there is no checkout page to send the customer to.
                if (PaymentResponseStatus.FAILED.equals(payment.status())
                        || PaymentResponseStatus.CANCELED.equals(payment.status())
                        || PaymentResponseStatus.EXPIRED.equals(payment.status())) {
                    throw declined(command, String.valueOf(payment.statusReason()), null);
                }
                return new PaymentResult(payment.id(), null);
            }
            String checkoutUrl = payment.links().checkout()
                    .map(link -> link.href())
                    .orElseThrow(() -> new PaymentException("No checkout URL in Mollie response"));

            return new PaymentResult(payment.id(), checkoutUrl);
        } catch (PaymentException e) {
            throw e;
        } catch (ClientError e) {
            // Only 422 is about this payment; 401/403 and the like are our own configuration.
            if (command.method() == CheckoutPaymentMethod.APPLE_PAY && e.code() == 422) {
                throw declined(command, reason(e), e);
            }
            throw mapClientError("createPayment", e);
        } catch (Exception e) {
            throw new PaymentException("Mollie createPayment failed: " + e.getMessage(), e);
        }
    }

    @Override
    public RefundResult refundPayment(RefundCommand command) {
        try {
            var refundBuilder = RefundRequest.builder()
                    .description(command.reason())
                    .amount(Amount.builder()
                            .currency("EUR")
                            .value(command.amount().setScale(2, RoundingMode.HALF_UP).toPlainString())
                            .build());
            if (!command.metadata().isEmpty()) {
                refundBuilder.metadata(Metadata.of(command.metadata()));
            }
            RefundRequest refundRequest = refundBuilder.build();

            // The SDK repeats a 5xx. The first attempt may have refunded, and the repeat's 4xx would then
            // report it as rejected.
            var call = mollieClient.refunds().create()
                    .paymentId(command.paymentId())
                    .refundRequest(refundRequest);
            call.retryConfig(RetryConfig.noRetries());
            if (command.idempotencyKey() != null) {
                call = call.idempotencyKey(command.idempotencyKey());
            }
            CreateRefundResponse response = call.call();

            String refundId = response.entityRefundResponse()
                    .map(refund -> refund.id())
                    .orElseThrow(() -> new PaymentException(
                            "Mollie refund failed for payment " + command.paymentId() + " — no response body"));

            return new RefundResult(refundId);
        } catch (PaymentException e) {
            throw e;
        } catch (ClientError e) {
            throw mapClientError("refundPayment", e);
        } catch (Exception e) {
            throw new PaymentException("Mollie refundPayment failed: " + e.getMessage(), e);
        }
    }

    @Override
    public RefundStatusResult getRefundStatus(String paymentId, String refundId) {
        try {
            var refund = mollieClient.refunds().get()
                    .request(GetRefundRequest.builder().paymentId(paymentId).refundId(refundId).build())
                    .call()
                    .entityRefundResponse()
                    .orElseThrow(() -> new PaymentException("Mollie refund not found: " + refundId));
            return new RefundStatusResult(
                    RefundStatusResult.Status.valueOf(refund.status().value().toUpperCase()),
                    new BigDecimal(refund.amount().value()),
                    refund.paymentId().orElse(paymentId));
        } catch (PaymentException e) {
            throw e;
        } catch (ClientError e) {
            throw mapClientError("getRefundStatus", e);
        } catch (Exception e) {
            throw new PaymentException("Mollie getRefundStatus failed: " + e.getMessage(), e);
        }
    }

    @Override
    public List<ProviderReversal> listReversals(String paymentId) {
        // One page each (Mollie default 50) — far more than a single order's payment ever collects.
        try {
            var refunds = mollieClient.refunds().list()
                    .request(ListRefundsRequest.builder().paymentId(paymentId).build())
                    .call()
                    .object()
                    .orElseThrow(() -> new PaymentException("Mollie returned no refund list for " + paymentId))
                    .embedded().refunds().stream()
                    .filter(r -> !ListEntityRefundStatus.FAILED.equals(r.status())
                            && !ListEntityRefundStatus.CANCELED.equals(r.status()))
                    .map(r -> new ProviderReversal(ProviderReversal.Type.REFUND, r.id(),
                            new BigDecimal(r.amount().value()),
                            r.metadata().map(Metadata::value).orElse(null) instanceof Map<?, ?> map
                                    && map.get("claimKey") instanceof String key ? key : null));
            var chargebacks = mollieClient.chargebacks().list()
                    .request(ListChargebacksRequest.builder().paymentId(paymentId).build())
                    .call()
                    .object()
                    .orElseThrow(() -> new PaymentException("Mollie returned no chargeback list for " + paymentId))
                    .embedded().chargebacks().stream()
                    .map(c -> new ProviderReversal(ProviderReversal.Type.CHARGEBACK, c.id(),
                            new BigDecimal(c.amount().value())));
            return Stream.concat(refunds, chargebacks).toList();
        } catch (PaymentException e) {
            throw e;
        } catch (ClientError e) {
            throw mapClientError("listReversals", e);
        } catch (Exception e) {
            throw new PaymentException("Mollie listReversals failed: " + e.getMessage(), e);
        }
    }

    @Override
    public Map<String, Object> requestApplePaySession(String validationUrl) {
        try {
            return mollieClient.wallets().requestApplePaySession()
                    .requestBody(RequestApplePayPaymentSessionRequestBody.builder()
                            .validationUrl(validationUrl).domain(appleDomain).build())
                    .call().entitySession2()
                    .orElseThrow(() -> new PaymentException("Mollie requestApplePaySession returned no session", null));
        } catch (ClientError e) {
            throw mapClientError("requestApplePaySession", e);
        } catch (PaymentException e) {
            throw e;
        } catch (Exception e) {
            throw new PaymentException("Mollie requestApplePaySession failed: " + e.getMessage(), e);
        }
    }

    private static PaymentDeclinedException declined(CreatePaymentCommand command, String reason, Throwable cause) {
        log.warn("Mollie declined Apple Pay for '{}': {}", command.description(), reason);
        return new PaymentDeclinedException(PaymentDeclinedException.CUSTOMER_MESSAGE, cause);
    }

    /**
     * Mollie's answer, for the log only: the SDK's getMessage() is always "API error occurred". Long
     * base64/hex runs are cut out, so an echoed Apple Pay token can never reach the log.
     */
    private static String reason(ClientError e) {
        return e.bodyAsString().orElse(String.valueOf(e.getMessage()))
                .replaceAll("[A-Za-z0-9+/=\\\\]{40,}", "[redacted]");
    }

    /** 429 = throttled (retry later), other 4xx = refused, anything else = ambiguous. */
    private static PaymentException mapClientError(String op, ClientError e) {
        if (e.code() >= 400 && e.code() < 500) {
            log.warn("Mollie rejected {} (HTTP {}): {}", op, e.code(), reason(e));
        }
        String msg = "Mollie rejected " + op + " (HTTP " + e.code() + "): " + e.getMessage();
        if (e.code() == 429) return new PaymentRetryLaterException(msg, e);
        if (e.code() >= 400 && e.code() < 500) return new PaymentRejectedException(msg, e);
        return new PaymentException("Mollie " + op + " failed: " + e.getMessage(), e);
    }

    @Override
    public PaymentDetails getPaymentDetails(String paymentId) {
        try {
            GetPaymentResponse response = mollieClient.payments().get()
                    .request(new GetPaymentRequest(paymentId))
                    .call();

            var payment = response.paymentResponse()
                    .orElseThrow(() -> new PaymentException("Mollie payment not found: " + paymentId));

            var method = payment.method() == null ? null : payment.method().orElse(null);
            // Apple Pay comes back as "creditcard" with a wallet.
            var paidWith = payment.details() == null ? null : payment.details().orElse(null);
            boolean applePay = paidWith != null && paidWith.wallet() != null
                    && PaymentDetailsWalletResponse.APPLEPAY.equals(paidWith.wallet().orElse(null));
            BigDecimal amount = new BigDecimal(payment.amount().value());
            var metadata = payment.metadata() == null ? null : payment.metadata().orElse(null);
            String orderNumber = metadata != null && metadata.value() instanceof Map<?, ?> map
                    && map.get("orderNumber") instanceof String s ? s : null;
            return new PaymentDetails(
                    payment.status().value(), applePay ? "applepay" : method == null ? null : method.value(),
                    amount, orderNumber);
        } catch (PaymentException e) {
            throw e;
        } catch (Exception e) {
            throw new PaymentException("Mollie getPayment failed: " + e.getMessage(), e);
        }
    }
}
