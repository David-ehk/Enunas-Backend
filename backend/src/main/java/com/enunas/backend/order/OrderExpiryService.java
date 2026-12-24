package com.enunas.backend.order;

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
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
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

    /** A customer can make us ask Mollie about their own unpaid order at most this often. */
    static final Duration CUSTOMER_CHECK_INTERVAL = Duration.ofMinutes(1);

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

    /** Provider payment id → last question to Mollie. In memory: after a restart every open order is asked once. */
    private final Map<String, Asked> lastAsked = new ConcurrentHashMap<>();

    /** {@code handled} is false until Mollie's answer was applied, so a failed attempt never holds up the job. */
    private record Asked(Instant at, boolean handled) {}

    /**
     * Asks Mollie about every order unpaid for more than 30 minutes and acts on the answer. Run by
     * {@link OrderExpiryScheduler}. One order's failure never stops the others.
     *
     * @return true when unpaid orders remain that need a later look
     */
    public boolean cancelExpiredPendingOrders() {
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(EXPIRY_MINUTES);
        List<UnpaidOrder> unpaid = orderRepository.findUnpaidCreatedBefore(OrderStatus.PENDING, cutoff);
        forgetSettled(unpaid);

        for (UnpaidOrder order : unpaid) {
            try {
                if (order.transactionId() == null) {
                    // The customer never got a payment page for this order.
                    cancel(order.orderId(), null, "payment not confirmed within " + EXPIRY_MINUTES + " minutes");
                } else {
                    settle(order, asked -> jobMayAsk(order, asked));
                }
            } catch (Exception e) {
                // Never cancel on doubt: Mollie unreachable or throttling says nothing about the payment.
                log.warn("Order expiry job: order {} kept, will ask again: {}", order.orderNumber(), e.getMessage());
            }
        }
        return !unpaid.isEmpty() && orderRepository.existsByStatusAndCreatedAtBefore(OrderStatus.PENDING, cutoff);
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
            boolean asked = order != null && settle(order, last -> isOlderThan(last, CUSTOMER_CHECK_INTERVAL));
            return asked ? orderService.getMyOrderById(orderId, buyer) : stored;
        } catch (Exception e) {
            log.warn("Payment check: order {} answered as stored: {}", stored.getOrderNumber(), e.getMessage());
            return stored;
        }
    }

    /** @return false when {@code mayAsk} refused, so Mollie was not asked */
    private boolean settle(UnpaidOrder order, Predicate<Asked> mayAsk) {
        Asked claim = claim(order.transactionId(), mayAsk);
        if (claim == null) return false;
        PaymentDetails details = paymentProvider.getPaymentDetails(order.transactionId());
        apply(order.orderId(), order.transactionId(), order.amount(), details);
        lastAsked.replace(order.transactionId(), claim, new Asked(claim.at(), true));
        return true;
    }

    /** Taken before the call, so parallel requests and failed calls count too. Null when refused. */
    private Asked claim(String transactionId, Predicate<Asked> mayAsk) {
        Asked last = lastAsked.get(transactionId);
        if (last != null && !mayAsk.test(last)) return null;
        Asked claim = new Asked(clock.instant(), false);
        boolean won = last == null
                ? lastAsked.putIfAbsent(transactionId, claim) == null
                : lastAsked.replace(transactionId, last, claim);
        return won ? claim : null;
    }

    /** A customer's early look does not replace the job's first one, 30 minutes after the order. */
    private boolean jobMayAsk(UnpaidOrder order, Asked last) {
        Instant firstLook = order.createdAt().plusMinutes(EXPIRY_MINUTES).atZone(ZoneId.systemDefault()).toInstant();
        return !last.handled() || last.at().isBefore(firstLook) || isOlderThan(last, RECHECK_INTERVAL);
    }

    private boolean isOlderThan(Asked last, Duration interval) {
        return !clock.instant().isBefore(last.at().plus(interval));
    }

    /** Keeps the map small. Entries younger than a minute stay: they still limit the customer's check. */
    private void forgetSettled(List<UnpaidOrder> unpaid) {
        Set<String> open = unpaid.stream().map(UnpaidOrder::transactionId).collect(Collectors.toSet());
        lastAsked.entrySet().removeIf(e -> !open.contains(e.getKey())
                && isOlderThan(e.getValue(), CUSTOMER_CHECK_INTERVAL));
    }

    /**
     * The one place where a provider answer changes an unpaid order: job, webhook and customer check all
     * end here, in any order and repeatedly. An order that is no longer PENDING is not ended again, and
     * no mail goes twice.
     *
     * @return false when the payment is paid but not with the expected amount: nothing was confirmed
     */
    public boolean apply(Long orderId, String transactionId, BigDecimal expected, PaymentDetails details) {
        if (details.isPaid()) {
            if (!details.hasAmount(expected)) {
                log.error("AMOUNT MISMATCH for payment {} of order {} — expected {}, got {}",
                        transactionId, orderId, expected, details.amount());
                return false;
            }
            orderService.confirmPaymentByWebhook(orderId);
        } else if (details.hasEnded()) {
            cancel(orderId, transactionId, "payment " + details.status() + " at the payment provider");
        } else {
            recordWaiting(orderId, details.awaitsBankTransfer());
        }
        return true;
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
