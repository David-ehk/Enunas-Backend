package com.enunas.backend.withdrawal;

import com.enunas.backend.brandpartner.BrandReturnAddress;
import com.enunas.backend.exception.OrderNotFoundException;
import com.enunas.backend.order.CancelReason;
import com.enunas.backend.order.Order;
import com.enunas.backend.order.OrderItemCancellationService;
import com.enunas.backend.order.dto.CancelOrderItemsDto;
import com.enunas.backend.user.User;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import com.enunas.backend.order.OrderLock;
import com.enunas.backend.order.ReturnService;
import com.enunas.backend.order.OrderItem;
import com.enunas.backend.order.OrderRepository;
import com.enunas.backend.order.OrderShipmentRepository;
import com.enunas.backend.order.OrderStatus;
import com.enunas.backend.order.ReturnOrder;
import com.enunas.backend.order.ReturnOrderRepository;
import com.enunas.backend.order.ReturnStatus;
import com.enunas.backend.order.ShippingAddress;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.user.EmailNormalizer;
import com.enunas.backend.withdrawal.WithdrawalItemDto.Reason;
import com.enunas.backend.withdrawal.WithdrawalItemDto.Status;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class WithdrawalService {

    static final String NOT_FOUND = "Bestellung nicht gefunden.";
    static final String NOT_PAID = "Diese Bestellung ist noch nicht bezahlt.";

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final OrderShipmentRepository orderShipmentRepository;
    private final ReturnOrderRepository returnOrderRepository;
    private final WithdrawalDeclarationRepository declarationRepository;
    private final OrderLock orderLock;
    private final ReturnService returnService;
    private final OrderItemCancellationService cancellationService;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;

    @Value("${security.jwt.secret-key}")
    private String ipHashSecret;

    /**
     * Stores the declaration, opens returns for delivered items and mails customer, brand and admin.
     * Deliberately no refund here: a brand may have shipped without entering it yet, so the admin
     * refunds not-shipped items with {@link #refund} only after the brand confirms.
     * Double submits: the order row lock serializes them, so the second sees ALREADY_WITHDRAWN; the
     * UNIQUE(order_item_id) index is only the backstop.
     */
    @Transactional
    public WithdrawalReceiptDto submit(WithdrawalRequestDto dto, String clientIp) {
        Order order = findOwnedPaidOrder(new WithdrawalLookupRequestDto(dto.orderNumber(), dto.email()));
        order = orderLock.lockFresh(order.getId()); // re-read under the lock: no TOCTOU on item state
        Map<Long, WithdrawalItemDto> state = itemsOf(order).stream()
                .collect(Collectors.toMap(WithdrawalItemDto::itemId, Function.identity()));
        Set<Long> ids = new HashSet<>(dto.itemIds());
        if (!state.keySet().containsAll(ids)) {
            throw new IllegalArgumentException("Ein gewählter Artikel gehört nicht zu dieser Bestellung.");
        }
        List<WithdrawalNotPossibleException.Blocked> blocked = ids.stream().map(state::get)
                .filter(i -> !i.withdrawable())
                .map(i -> new WithdrawalNotPossibleException.Blocked(i.itemId(), i.reasonNotWithdrawable())).toList();
        if (!blocked.isEmpty()) throw new WithdrawalNotPossibleException(blocked);

        Instant now = Instant.now();
        WithdrawalDeclaration decl = declarationRepository.saveAndFlush(WithdrawalDeclaration.builder()
                .orderId(order.getId()).email(order.getBuyer().getEmail()).receivedAt(now)
                .ipHash(sha256Hex(clientIp + ipHashSecret)).note(dto.note()).orderItemIds(ids).build());

        List<Long> delivered = ids.stream().filter(id -> state.get(id).status() == Status.DELIVERED).toList();
        List<String> returnNumbers = delivered.isEmpty() ? List.of()
                : returnService.requestWithdrawalReturns(order, delivered);

        Map<Long, Integer> returned = returnOrderRepository.returnedUnits(order.getId());
        List<WithdrawalReceivedEvent.Line> lines = new ArrayList<>();
        for (OrderItem i : order.getItems()) {
            if (!ids.contains(i.getId())) continue;
            Status status = state.get(i.getId()).status();
            var brand = i.getVariant().getProduct().getBrand();
            BrandReturnAddress address = BrandReturnAddress.of(brand);
            lines.add(new WithdrawalReceivedEvent.Line(i.getProductSnapshotName() + " (" + i.getVariantSnapshotColor()
                    + ", " + i.getVariantSnapshotSize() + ") × " + i.getQuantity(),
                    brand.getBrandName(), brand.notificationEmail(), status,
                    status == Status.NOT_SHIPPED ? null
                            : address.isRoutable() ? address.formatted() : BrandReturnAddress.UNAVAILABLE,
                    status == Status.DELIVERED && returned.getOrDefault(i.getId(), 0) >= i.getQuantity()));
        }
        eventPublisher.publishEvent(new WithdrawalReceivedEvent(
                order.getBuyer().getEmail(), customerName(order), order.getOrderNumber(), now, dto.note(), lines));
        return new WithdrawalReceiptDto(decl.getId(), now, order.getOrderNumber(), returnNumbers);
    }

    // ponytail: item state per declaration (a few queries each); fine for an admin page of 50, batch if it gets slow.
    @Transactional(readOnly = true)
    public Page<WithdrawalSummaryDto> list(Pageable pageable) {
        return declarationRepository.findAllByOrderByReceivedAtDescIdDesc(pageable).map(this::summaryOf);
    }

    /**
     * The admin refunds the chosen withdrawn items: those not shipped and not yet refunded are cancelled,
     * one cancellation per brand (refund at Mollie + ledger reversal). Not transactional itself: each
     * cancellation commits on its own, so a failure part-way keeps the brands already refunded and the
     * same click again does the rest.
     */
    public WithdrawalSummaryDto refund(Long declarationId, WithdrawalRefundRequestDto dto, User admin) {
        record Open(Long orderId, Map<Long, List<Long>> itemIdsByBrand) {}
        Open open = transactionTemplate.execute(s -> {
            WithdrawalDeclaration d = declaration(declarationId);
            if (!d.getOrderItemIds().containsAll(dto.itemIds())) {
                throw new IllegalArgumentException("Ein gewählter Artikel gehört nicht zu diesem Widerruf.");
            }
            Order order = orderRepository.findById(d.getOrderId()).orElseThrow();
            List<WithdrawalItemDto> chosen = itemsOf(d, order).stream()
                    .filter(i -> dto.itemIds().contains(i.itemId()) && refundOpen(i)).toList();
            if (!dto.withoutBrandAnswer() && !chosen.stream().allMatch(WithdrawalItemDto::notShippedConfirmed)) {
                throw new IllegalStateException("Die Marke hat noch nicht geantwortet. Bitte bestätige, dass du "
                        + "ohne Antwort erstatten willst"); // -> 409
            }
            Set<Long> ids = chosen.stream().map(WithdrawalItemDto::itemId).collect(Collectors.toSet());
            return new Open(order.getId(), order.getItems().stream().filter(i -> ids.contains(i.getId())).collect(
                    Collectors.groupingBy(OrderItem::getBrandId, Collectors.mapping(OrderItem::getId, Collectors.toList()))));
        });
        if (open.itemIdsByBrand().isEmpty()) {
            throw new IllegalStateException("Nichts zu erstatten: die Artikel sind schon erstattet oder laut System "
                    + "versendet (dann läuft es über die Retoure)."); // -> 409
        }
        open.itemIdsByBrand().values().forEach(ids -> {
            CancelOrderItemsDto cancel = new CancelOrderItemsDto();
            cancel.setOrderItemIds(ids);
            cancel.setReason(CancelReason.CUSTOMER_REQUEST);
            cancel.setNote("Widerruf #" + declarationId);
            cancellationService.cancelItems(open.orderId(), cancel, admin);
        });
        return transactionTemplate.execute(s -> summaryOf(declaration(declarationId)));
    }

    private WithdrawalDeclaration declaration(Long id) {
        return declarationRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Widerruf nicht gefunden."));
    }

    private WithdrawalSummaryDto summaryOf(WithdrawalDeclaration d) {
        Order order = orderRepository.findById(d.getOrderId()).orElseThrow();
        List<WithdrawalItemDto> items = itemsOf(d, order);
        return new WithdrawalSummaryDto(d.getId(), order.getOrderNumber(), d.getEmail(), d.getReceivedAt(), items,
                items.stream().anyMatch(WithdrawalService::refundOpen), d.getNote());
    }

    private List<WithdrawalItemDto> itemsOf(WithdrawalDeclaration d, Order order) {
        return itemsOf(order).stream().filter(i -> d.getOrderItemIds().contains(i.itemId())).toList();
    }

    /** Withdrawn, not shipped per the system, not cancelled yet: the admin still has to refund it. */
    private static boolean refundOpen(WithdrawalItemDto i) {
        return i.status() == Status.NOT_SHIPPED && i.reasonNotWithdrawable() != Reason.CANCELLED;
    }

    private static String sha256Hex(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // SHA-256 is mandatory in every JRE
        }
    }

    @Transactional(readOnly = true)
    public WithdrawalLookupDto lookup(WithdrawalLookupRequestDto dto) {
        Order order = findOwnedPaidOrder(dto);
        return new WithdrawalLookupDto(order.getOrderNumber(), customerName(order), itemsOf(order));
    }

    /** First and last name of the shipping address; null without one. */
    private static String customerName(Order order) {
        ShippingAddress a = order.getShippingAddress();
        if (a == null) return null;
        String name = Stream.of(a.getFirstName(), a.getLastName()).filter(StringUtils::hasText)
                .collect(Collectors.joining(" "));
        return name.isEmpty() ? null : name;
    }

    /** Unknown order and wrong email are indistinguishable (same exception, same message). */
    Order findOwnedPaidOrder(WithdrawalLookupRequestDto dto) {
        Order order = orderRepository.findByOrderNumber(dto.orderNumber().trim())
                .filter(o -> EmailNormalizer.normalize(dto.email()).equals(o.getBuyer().getEmail()))
                .orElseThrow(() -> new OrderNotFoundException(NOT_FOUND));
        boolean paid = paymentRepository.findByOrderId(order.getId()).map(p -> p.getPaidAt() != null).orElse(false);
        if (!paid) throw new IllegalStateException(NOT_PAID); // -> 409
        return order;
    }

    /** Per-item withdrawal state of an order; the submit flow calls this on its locked order. */
    List<WithdrawalItemDto> itemsOf(Order order) {
        Long orderId = order.getId();
        Set<Long> withdrawn = declarationRepository.findWithdrawnItemIds(orderId);
        Map<Long, Integer> returned = returnOrderRepository.returnedUnits(orderId);
        boolean passed = order.isWithdrawalPeriodOver(Instant.now());
        Map<Long, ReturnStatus> returnStatus = new HashMap<>(); // oldest first, so the newest return wins
        for (ReturnOrder r : returnOrderRepository.findByOrder_IdOrderByIdAsc(orderId)) {
            r.getItems().forEach(ri -> returnStatus.put(ri.getOrderItem().getId(), r.getStatus()));
        }

        return order.getItems().stream().map(i -> {
            boolean neverLeft = i.getNotShippedConfirmedAt() != null;
            Status status = neverLeft || !orderShipmentRepository.brandShipped(orderId, i.getBrandId()) ? Status.NOT_SHIPPED
                    : order.getDeliveredAt() != null ? Status.DELIVERED : Status.SHIPPED;
            Reason reason = reasonFor(i, withdrawn, returned, passed);
            return new WithdrawalItemDto(i.getId(), i.getProductSnapshotName(), i.getBrandSnapshotName(),
                    i.getVariantSnapshotSize(), i.getVariantSnapshotColor(), i.getQuantity(), status,
                    order.withdrawalDeadline(), reason == null, reason, i.getBrandId(), neverLeft,
                    returnStatus.get(i.getId()));
        }).toList();
    }

    private static Reason reasonFor(OrderItem i, Set<Long> withdrawn, Map<Long, Integer> returned, boolean passed) {
        // Cancelling a whole order leaves its items unmarked.
        if (i.isCancelled() || i.getOrder().getStatus() == OrderStatus.CANCELLED) return Reason.CANCELLED;
        if (withdrawn.contains(i.getId())) return Reason.ALREADY_WITHDRAWN;
        if (returned.getOrDefault(i.getId(), 0) >= i.getQuantity()) return Reason.ALREADY_RETURNED;
        return passed ? Reason.DEADLINE_PASSED : null;
    }
}
