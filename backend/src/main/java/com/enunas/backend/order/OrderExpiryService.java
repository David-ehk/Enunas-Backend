package com.enunas.backend.order;

import com.enunas.backend.user.BestEffortMail;
import com.enunas.backend.discount.DiscountService;
import com.enunas.backend.order.dto.OrderResponseDto;
import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentDetails;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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

    /**
     * Outside the scheduler's window a failed attempt is repeated after this time; inside it, on the next
     * run. Shorter would let an order that always fails keep the database awake.
     */
    static final Duration RETRY_INTERVAL = Duration.ofHours(1);

    /** A customer can make us ask Mollie about their own unpaid order at most this often. */
    static final Duration CUSTOMER_CHECK_INTERVAL = Duration.ofMinutes(1);

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentProvider paymentProvider;
    private final OrderService orderService;
    private final PaymentConfirmationService paymentConfirmationService;
    private final OrderLock orderLock;
    private final TransactionTemplate transactionTemplate;
    private final EmailService emailService;
    private final EmailTemplates templates;
    private final DiscountService discountService;
    private final Clock clock;

    // Two rules, two records, both provider payment id → time and in memory: after a restart every open
    // order is asked once. Kept apart so that a customer's check can never delay the job.

    /** Written after Mollie's answer was applied, so a failed attempt is repeated on the job's next run. */
    private final Map<String, Instant> handledByJob = new ConcurrentHashMap<>();
    /** Written before Mollie is asked, so parallel requests and failed calls count too. */
    private final Map<String, Instant> checkedByCustomer = new ConcurrentHashMap<>();

    /**
     * Asks Mollie about every order unpaid for more than 30 minutes and acts on the answer. Run by
     * {@link OrderExpiryScheduler}. One order's failure never stops the others.
     *
     * @return when the first of the orders that are still unpaid has to be looked at again; empty when none is left
     */
    public Optional<Instant> cancelExpiredPendingOrders() {
        Instant started = clock.instant();
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(EXPIRY_MINUTES);
        List<UnpaidOrder> unpaid = orderRepository.findUnpaidCreatedBefore(OrderStatus.PENDING, cutoff);
        forgetSettled(unpaid);

        for (UnpaidOrder order : unpaid) {
            try {
                if (order.transactionId() == null) {
                    // The customer never got a payment page for this order.
                    cancel(order.orderId(), null, "payment not confirmed within " + EXPIRY_MINUTES + " minutes");
                } else if (isOver(handledByJob.get(order.transactionId()), RECHECK_INTERVAL)) {
                    settle(order);
                    handledByJob.put(order.transactionId(), clock.instant());
                }
            } catch (Exception e) {
                // Never cancel on doubt: Mollie unreachable or throttling says nothing about the payment.
                log.warn("Order expiry job: order {} kept, will ask again: {}", order.orderNumber(), e.getMessage());
            }
        }
        if (unpaid.isEmpty()) return Optional.empty();
        return orderRepository.findUnpaidCreatedBefore(OrderStatus.PENDING, cutoff).stream()
                .map(order -> nextCheck(order, started)).min(Comparator.naturalOrder());
    }

    /** An order that was due in this run and is not handled failed: it must not wait six hours again. */
    private Instant nextCheck(UnpaidOrder order, Instant started) {
        Instant handled = order.transactionId() == null ? null : handledByJob.get(order.transactionId());
        Instant due = handled == null ? started : handled.plus(RECHECK_INTERVAL);
        return due.isAfter(started) ? due : started.plus(RETRY_INTERVAL);
    }

    /**
     * The customer looks at their own order. Mollie sends no webhook while a payment is "open", which a
     * chosen bank transfer may be, so this is how it is noticed before the job's first look.
     *
     * @return the order after Mollie's answer; as stored when it is not waiting for a payment, Mollie was
     *         asked less than a minute ago, or Mollie cannot be reached
     */
    public OrderResponseDto checkPayment(Long orderId, User buyer) {
        OrderResponseDto stored = orderService.getMyOrderById(orderId, buyer);
        if (stored.getStatus() != OrderStatus.PENDING || stored.getMolliePaymentId() == null) return stored;
        try {
            UnpaidOrder order = orderRepository.findUnpaid(OrderStatus.PENDING, orderId).orElse(null);
            if (order == null || !claimCustomerCheck(order.transactionId())) return stored;
            settle(order);
            return orderService.getMyOrderById(orderId, buyer);
        } catch (Exception e) {
            log.warn("Payment check: order {} answered as stored: {}", stored.getOrderNumber(), e.getMessage());
            return stored;
        }
    }

    private void settle(UnpaidOrder order) {
        PaymentDetails details = paymentProvider.getPaymentDetails(order.transactionId());
        if (apply(order.orderId(), order.transactionId(), order.amount(), details) == PaymentConfirmation.CONFIRMED) {
            // Normal once in a while. On every order it means that Mollie's webhooks do not reach us.
            log.warn("Order {} was paid at Mollie but no webhook confirmed it", order.orderNumber());
        }
    }

    /** @return false when the customer's last check was less than a minute ago, or a parallel one won */
    private boolean claimCustomerCheck(String transactionId) {
        Instant last = checkedByCustomer.get(transactionId);
        if (!isOver(last, CUSTOMER_CHECK_INTERVAL)) return false;
        Instant now = clock.instant();
        return last == null
                ? checkedByCustomer.putIfAbsent(transactionId, now) == null
                : checkedByCustomer.replace(transactionId, last, now);
    }

    private boolean isOver(Instant last, Duration interval) {
        return last == null || !clock.instant().isBefore(last.plus(interval));
    }

    /** Keeps both maps small. */
    private void forgetSettled(List<UnpaidOrder> unpaid) {
        handledByJob.keySet().retainAll(unpaid.stream().map(UnpaidOrder::transactionId).collect(Collectors.toSet()));
        checkedByCustomer.values().removeIf(last -> isOver(last, CUSTOMER_CHECK_INTERVAL));
    }

    /**
     * The one place where a provider answer changes an unpaid order: job, webhook and customer check all
     * end here, in any order and repeatedly. An order that is no longer PENDING is not ended again, and
     * no mail goes twice.
     */
    public PaymentConfirmation apply(Long orderId, String transactionId, BigDecimal expected, PaymentDetails details) {
        if (details.isPaid()) {
            if (!details.hasAmount(expected)) {
                log.error("AMOUNT MISMATCH for payment {} of order {} — expected {}, got {}",
                        transactionId, orderId, expected, details.amount());
                return PaymentConfirmation.AMOUNT_MISMATCH;
            }
            return paymentConfirmationService.confirmPaymentByWebhook(orderId, details.method());
        }
        if (details.hasEnded()) {
            cancel(orderId, transactionId, "payment " + details.status() + " at the payment provider");
        } else {
            recordWaiting(orderId, details.awaitsBankTransfer());
        }
        return PaymentConfirmation.NOT_CONFIRMED;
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
        BestEffortMail.send(log, mail.template(), "order=" + mail.orderNumber(), () -> {
            emailService.sendHtmlEmail(mail.to(), mail.subject(), templates.render(mail.template(), mail.vars()));
        });
    }
}
