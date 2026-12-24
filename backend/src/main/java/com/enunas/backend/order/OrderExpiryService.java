package com.enunas.backend.order;

import com.enunas.backend.discount.DiscountService;
import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentDetails;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Ends orders that will not be paid. The payment provider decides when that is: a bank transfer may
 * take days, and as long as Mollie would still accept money the order stays PENDING. Otherwise a
 * customer could pay an order we already cancelled.
 *
 * <p>Provider calls run outside any transaction and without the order lock. What they answer may be
 * old by the time the lock is held, so every write below re-checks the order first. An order never
 * holds stock before PAID, so ending one restores none.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderExpiryService {

    static final int EXPIRY_MINUTES = 30;

    /** How often Mollie is asked about an order it still holds open. Its webhook normally comes first. */
    static final Duration RECHECK_INTERVAL = Duration.ofHours(6);

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentProvider paymentProvider;
    private final OrderService orderService;
    private final OrderLock orderLock;
    private final TransactionTemplate transactionTemplate;
    private final EmailService emailService;
    private final EmailTemplates templates;
    private final DiscountService discountService;
    private final Clock clock;

    /** Provider payment id → when to ask Mollie again. In memory: after a restart every open order is asked once. */
    private final Map<String, Instant> askAgainAt = new ConcurrentHashMap<>();

    /**
     * Asks Mollie about every order unpaid for more than 30 minutes and acts on the answer. Run by
     * {@link OrderExpiryScheduler}. One order's failure never stops the others.
     *
     * @return true when unpaid orders remain that need a later look
     */
    public boolean cancelExpiredPendingOrders() {
        List<UnpaidOrder> unpaid = orderRepository.findUnpaidCreatedBefore(
                OrderStatus.PENDING, LocalDateTime.now().minusMinutes(EXPIRY_MINUTES));
        askAgainAt.keySet().retainAll(unpaid.stream().map(UnpaidOrder::transactionId).collect(Collectors.toSet()));

        boolean anyLeft = false;
        for (UnpaidOrder order : unpaid) {
            try {
                anyLeft |= !settle(order);
            } catch (Exception e) {
                // Never cancel on doubt: Mollie unreachable or throttling says nothing about the payment.
                log.warn("Order expiry job: order {} kept, will ask again: {}", order.orderNumber(), e.getMessage());
                anyLeft = true;
            }
        }
        return anyLeft;
    }

    /** @return true when the order needs no later look */
    private boolean settle(UnpaidOrder order) {
        if (order.transactionId() == null) {
            // The customer never got a payment page for this order.
            cancel(order.orderId(), null, "payment not confirmed within " + EXPIRY_MINUTES + " minutes");
            return true;
        }
        Instant askAt = askAgainAt.get(order.transactionId());
        if (askAt != null && clock.instant().isBefore(askAt)) return false;

        PaymentDetails details = paymentProvider.getPaymentDetails(order.transactionId());
        if (details.isPaid()) {
            if (!details.hasAmount(order.amount())) {
                log.error("Order expiry job: AMOUNT MISMATCH for payment {} of order {} — expected {}, got {}",
                        order.transactionId(), order.orderNumber(), order.amount(), details.amount());
                return keep(order);
            }
            log.warn("Order expiry job: order {} was paid but no webhook confirmed it", order.orderNumber());
            orderService.confirmPaymentByWebhook(order.orderId());
            return true;
        }
        applyUnpaid(order.orderId(), order.transactionId(), details);
        return details.hasEnded() || keep(order);
    }

    private boolean keep(UnpaidOrder order) {
        askAgainAt.put(order.transactionId(), clock.instant().plus(RECHECK_INTERVAL));
        return false;
    }

    /**
     * Applies a provider answer other than "paid" to the order. Called by the job and by the webhook, in
     * any order and repeatedly: an order that is no longer PENDING is left alone and no mail goes twice.
     */
    public void applyUnpaid(Long orderId, String transactionId, PaymentDetails details) {
        if (details.hasEnded()) {
            cancel(orderId, transactionId, "payment " + details.status() + " at the payment provider");
        } else {
            recordWaiting(orderId, details.awaitsBankTransfer());
        }
    }

    private void cancel(Long orderId, String transactionId, String reason) {
        Mail mail = transactionTemplate.execute(status -> {
            Order order = orderLock.lockFresh(orderId);
            if (order.getStatus() != OrderStatus.PENDING) return null;
            // A webhook may have linked a payment since the caller looked; that one was not asked about.
            String linked = paymentRepository.findByOrderId(orderId).map(Payment::getTransactionId).orElse(null);
            if (!Objects.equals(linked, transactionId)) return null;

            order.setStatus(OrderStatus.CANCELLED);
            order.setCancellationNote("Order expired — " + reason + ".");
            // Reserved at checkout, before payment: an expired order never completes, so give it back.
            discountService.releaseUsageOnce(order);
            log.info("Order {} cancelled: {}", order.getOrderNumber(), reason);
            return new Mail(order.getBuyer().getEmail(), order.getOrderNumber(),
                    "Deine Bestellung " + order.getOrderNumber() + " ist abgelaufen",
                    "order-expired", Map.of("orderNumber", order.getOrderNumber()));
        });
        send(mail);
    }

    /** Follows Mollie's last answer, because the customer can switch the method until it is paid. */
    private void recordWaiting(Long orderId, boolean waiting) {
        Mail mail = transactionTemplate.execute(status -> {
            Order order = orderLock.lockFresh(orderId);
            if (order.getStatus() != OrderStatus.PENDING) return null;
            Payment payment = paymentRepository.findByOrderId(orderId).orElseThrow();
            payment.setAwaitingBankTransfer(waiting);
            if (!waiting || payment.isBankTransferMailSent()) return null;

            payment.setBankTransferMailSent(true);
            log.info("Order {} waits for a bank transfer", order.getOrderNumber());
            return new Mail(order.getBuyer().getEmail(), order.getOrderNumber(),
                    "Deine Bestellung " + order.getOrderNumber() + " wartet auf deine Überweisung",
                    "bank-transfer-pending", Map.of("orderNumber", order.getOrderNumber(),
                            "amount", EmailTemplates.money(order.getTotal(), order.getCurrency())));
        });
        send(mail);
    }

    private record Mail(String to, String orderNumber, String subject, String template, Map<String, String> vars) {}

    /** After the commit, so a rollback never leaves a mail behind. Best-effort, like every order mail. */
    private void send(Mail mail) {
        if (mail == null) return;
        try {
            emailService.sendHtmlEmail(mail.to(), mail.subject(), templates.render(mail.template(), mail.vars()));
        } catch (Exception e) {
            log.error("EMAIL_DELIVERY_FAILURE type={} order={} reason={}",
                    mail.template(), mail.orderNumber(), e.getMessage());
        }
    }
}
