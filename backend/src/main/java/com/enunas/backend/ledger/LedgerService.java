package com.enunas.backend.ledger;

import com.enunas.backend.brandpartner.brandeconomics.BrandEconomics;
import com.enunas.backend.brandpartner.brandeconomics.BrandEconomicsRepository;
import com.enunas.backend.business.shared.BerlinMonths;
import com.enunas.backend.order.Order;
import com.enunas.backend.order.OrderItem;
import com.enunas.backend.order.OrderShippingSnapshot;
import com.enunas.backend.order.RefundQuote;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class LedgerService {

    private final LedgerRepository ledgerRepository;
    private final BrandEconomicsRepository brandEconomicsRepository;
    private final Clock clock;

    @Value("${enunas.platform.commission-rate:0.18}")
    private BigDecimal globalCommissionRate;

    @Value("${enunas.payout.hold-days:30}")
    private int holdDays;

    /**
     * Creates one LedgerEntry (ORDER_PAYMENT) per OrderItem and increments each brand's
     * pendingBalance and lifetimeRevenue. Idempotent — safe to call on duplicate webhooks.
     */
    @Transactional
    public void recordOrderPayment(Order order) {
        if (ledgerRepository.existsByOrderIdAndEntryType(order.getId(), LedgerEntryType.ORDER_PAYMENT)) {
            log.warn("LedgerService: ORDER_PAYMENT already recorded for orderId={}; skipping", order.getId());
            return;
        }

        LocalDateTime eligibleAt = LocalDateTime.now().plusDays(holdDays);
        Map<Long, BigDecimal> pendingIncrement  = new HashMap<>();
        List<LedgerEntry> entries = new ArrayList<>();

        for (OrderItem item : order.getItems()) {
            Long brandId = item.getBrandId();
            if (brandId == null) {
                log.warn("LedgerService: skipping item {} with no brand (orderId={})", item.getId(), order.getId());
                continue;
            }
            // The OrderItem snapshot is authoritative — it already folds in any discount and VAT.
            // Post-V5 items carry the explicit net/VAT split; legacy items recompute on the gross.
            BigDecimal rate = item.getCommissionRate() != null
                    ? item.getCommissionRate() : resolveBrandRate(brandId);

            BigDecimal total, fee, payout, commissionNet, commissionVat, brandNetRevenue;
            if (item.getCommissionNet() != null) {
                commissionNet   = item.getCommissionNet();
                commissionVat   = item.getCommissionVat();
                brandNetRevenue = item.getBrandNetRevenue();
                payout          = item.getBrandPayout();
                total           = item.getCustomerGrossAfterDiscount() != null
                        ? item.getCustomerGrossAfterDiscount() : item.getLineTotal();
                fee             = commissionNet; // platformFee mirrors net commission going forward
            } else {
                // Legacy pre-V5 order: gross fee, no VAT split.
                BigDecimal lineTotal = item.getLineTotal();
                fee    = item.getPlatformFeeAmount() != null
                        ? item.getPlatformFeeAmount()
                        : lineTotal.multiply(rate).setScale(2, RoundingMode.HALF_UP);
                payout = item.getBrandPayoutAmount() != null
                        ? item.getBrandPayoutAmount()
                        : lineTotal.subtract(fee);
                total  = lineTotal;
                commissionNet = null; commissionVat = null; brandNetRevenue = null;
            }

            entries.add(LedgerEntry.builder()
                    .orderId(order.getId())
                    .orderItemId(item.getId())
                    .brandPartnerId(brandId)
                    .totalAmount(total)
                    .platformFee(fee)
                    .brandPayout(payout)
                    .commissionNet(commissionNet)
                    .commissionVat(commissionVat)
                    .brandNetRevenue(brandNetRevenue)
                    .commissionRate(rate)
                    .currency(order.getCurrency())
                    .entryType(LedgerEntryType.ORDER_PAYMENT)
                    .bookingDate(bookingDate())
                    .status(LedgerEntryStatus.PENDING_RELEASE)
                    .payoutEligibleAt(eligibleAt)
                    .movedToAvailable(false)
                    .build());

            pendingIncrement.merge(brandId, payout, BigDecimal::add);
        }

        ledgerRepository.saveAll(entries);

        for (Long brandId : pendingIncrement.keySet()) {
            BrandEconomics eco = economicsOf(brandId, "record ORDER_PAYMENT");
            eco.creditHeld(pendingIncrement.get(brandId));
            brandEconomicsRepository.save(eco);
        }

        log.info("LedgerService: recorded {} entries for orderId={}", entries.size(), order.getId());
    }

    /**
     * Creates one LedgerEntry (SHIPPING_REVENUE) per {@link OrderShippingSnapshot} and increments
     * each brand's pendingBalance/lifetimeRevenue — the same hold-then-release pipeline product
     * entries use. platformFee/commissionNet/commissionVat are always ZERO here, so shipping money
     * cannot leak into commission math by construction, not just by convention. Idempotent — safe
     * to call on duplicate webhooks.
     */
    @Transactional
    public void recordShippingRevenue(Order order, List<OrderShippingSnapshot> snapshots) {
        if (snapshots.isEmpty()) return;
        if (ledgerRepository.existsByOrderIdAndEntryType(order.getId(), LedgerEntryType.SHIPPING_REVENUE)) {
            log.warn("LedgerService: SHIPPING_REVENUE already recorded for orderId={}; skipping", order.getId());
            return;
        }

        LocalDateTime eligibleAt = LocalDateTime.now().plusDays(holdDays);
        Map<Long, BigDecimal> pendingIncrement  = new HashMap<>();
        List<LedgerEntry> entries = new ArrayList<>();

        for (OrderShippingSnapshot snapshot : snapshots) {
            entries.add(LedgerEntry.builder()
                    .orderId(order.getId())
                    .brandPartnerId(snapshot.getBrandPartnerId())
                    .totalAmount(snapshot.getAmount())
                    .platformFee(BigDecimal.ZERO)
                    .brandPayout(snapshot.getAmount())
                    .commissionNet(BigDecimal.ZERO)
                    .commissionVat(BigDecimal.ZERO)
                    .commissionRate(BigDecimal.ZERO)
                    .currency(snapshot.getCurrency())
                    .entryType(LedgerEntryType.SHIPPING_REVENUE)
                    .bookingDate(bookingDate())
                    .status(LedgerEntryStatus.PENDING_RELEASE)
                    .payoutEligibleAt(eligibleAt)
                    .movedToAvailable(false)
                    .build());

            pendingIncrement.merge(snapshot.getBrandPartnerId(), snapshot.getAmount(), BigDecimal::add);
        }

        ledgerRepository.saveAll(entries);

        for (Long brandId : pendingIncrement.keySet()) {
            BrandEconomics eco = economicsOf(brandId, "record SHIPPING_REVENUE");
            eco.creditHeld(pendingIncrement.get(brandId));
            brandEconomicsRepository.save(eco);
        }

        log.info("LedgerService: recorded {} SHIPPING_REVENUE entries for orderId={}", entries.size(), order.getId());
    }

    /**
     * Order-wide reversal: reverses EVERY brand's product AND shipping entries at the same
     * fraction of {@code order.getTotal()}. Correct only when the whole order is being reversed —
     * an admin pre-shipment cancel, or a chargeback against the entire payment. A full-order
     * reversal undoes everything, product and shipping alike.
     *
     * <p>For a return, use {@link #recordReturnReversal} instead — it books exactly a RefundQuote.
     *
     * <p>Both idempotency guards (product and shipping) are checked ONCE per call, before looping
     * brands — a duplicate webhook for the same {@code externalRefundId} must skip the whole
     * reversal, not just the first brand touched.
     */
    @Transactional
    public void recordRefund(Order order, BigDecimal refundAmount, String externalRefundId) {
        boolean productAlreadyDone = externalRefundId != null &&
                isRefundAlreadyRecorded(externalRefundId);
        boolean shippingAlreadyDone = externalRefundId != null &&
                isRefundAlreadyRecorded(shippingRef(externalRefundId));
        if (productAlreadyDone && shippingAlreadyDone) {
            log.warn("LedgerService: REFUND_REVERSAL already recorded for externalRefundId={}; skipping", externalRefundId);
            return;
        }

        BigDecimal fraction = fractionOf(refundAmount, order.getTotal());
        for (Long brandId : brandIdsOf(order)) {
            if (!productAlreadyDone) reverseProductEntries(order, brandId, fraction, externalRefundId);
            if (!shippingAlreadyDone) reverseShippingEntries(order, brandId, fraction, externalRefundId);
        }
    }

    /** The brands that have items in the order. */
    public Set<Long> brandIdsOf(Order order) {
        Set<Long> brandIds = new HashSet<>();
        for (OrderItem item : order.getItems()) {
            if (item.getBrandId() != null) brandIds.add(item.getBrandId());
        }
        return brandIds;
    }

    /** True when the order already has a REFUND_REVERSAL, from any refund. */
    public boolean hasRefunds(Long orderId) {
        return ledgerRepository.existsByOrderIdAndEntryType(orderId, LedgerEntryType.REFUND_REVERSAL);
    }

    /** Exactly the quote: one product REFUND_REVERSAL (+ one shipping reversal when quote.shippingAmount() > 0). Idempotent on refundId. */
    @Transactional
    public void recordReturnReversal(Order order, Long brandId, RefundQuote quote, String refundId) {
        if (isRefundAlreadyRecorded(refundId)) {
            log.warn("LedgerService: REFUND_REVERSAL already recorded for externalRefundId={}; skipping", refundId);
            return;
        }
        List<LedgerEntry> originals = ledgerRepository.findActivePaymentEntriesByOrderAndBrand(order.getId(), brandId);
        for (RefundQuote.Line line : quote.lines()) {
            LedgerEntry original = originalOf(originals, line.orderItemId());
            Split split = new Split(line.commissionNet(), line.commissionVat(), line.brandPayout());
            BigDecimal rate = original == null ? resolveBrandRate(brandId) : original.getCommissionRate();
            saveReversal(order, brandId, reversalRow(line.orderItemId(), split, rate, original, refundId));
        }
        if (quote.shippingAmount().signum() > 0) {
            reverseShippingEntries(order, brandId, BigDecimal.ONE, refundId);
        }
        log.info("LedgerService: reversed return exactly for orderId={} brandId={} payout={} shipping={}",
                order.getId(), brandId, quote.brandPayout(), quote.shippingAmount());
    }

    /** True once any shipping REFUND_REVERSAL exists for this brand on this order (any claim, cancellation or return). */
    public boolean isShippingReversed(Long orderId, Long brandId) {
        return ledgerRepository.existsShippingReversal(orderId, brandId);
    }

    /**
     * Pre-shipment item cancellation: reverses exactly these items' own product entries — no
     * fraction, no proration. Idempotent per {@code refundId}.
     */
    @Transactional
    public void recordItemCancellationReversal(Order order, List<OrderItem> items, String refundId) {
        if (isRefundAlreadyRecorded(refundId)) {
            log.warn("LedgerService: REFUND_REVERSAL already recorded for externalRefundId={}; skipping", refundId);
            return;
        }
        Long brandId = items.get(0).getBrandId();
        List<LedgerEntry> originals = ledgerRepository.findActivePaymentEntriesByOrderAndBrand(order.getId(), brandId);
        BigDecimal payout = BigDecimal.ZERO;
        for (OrderItem item : items) {
            BigDecimal fee = nz(item.getCommissionNet()), vat = nz(item.getCommissionVat());
            BigDecimal itemPayout = nz(item.getBrandPayoutAmount());
            LedgerEntry original = originalOf(originals, item.getId());
            Split split = new Split(fee, vat, itemPayout);
            saveReversal(order, brandId,
                    reversalRow(item.getId(), split, item.getCommissionRate(), original, refundId));
            payout = payout.add(itemPayout);
        }
        log.info("LedgerService: reversed {} cancelled item(s) exactly for orderId={} brandId={} payout={}",
                items.size(), order.getId(), brandId, payout);
    }

    /**
     * True if {@code refundId} already has a REFUND_REVERSAL ledger entry recorded — under ANY claim
     * or return, not just the caller's. Used by manual reconciliation to catch a mistyped/reused
     * refund id before it silently skips the reversal write (see
     * {@link #recordItemCancellationReversal}'s own idempotency guard, which is correct for retries
     * of the SAME claim but must not be relied on to catch a different claim reusing someone else's id).
     */
    public boolean isRefundAlreadyRecorded(String refundId) {
        return ledgerRepository.existsByExternalReferenceIdAndEntryType(refundId, LedgerEntryType.REFUND_REVERSAL);
    }

    /** A brand left with no active items never ships: reverse its whole shipping revenue. Idempotent. */
    @Transactional
    public void reverseShippingForEmptiedBrand(Order order, Long brandId, String refundId) {
        if (isRefundAlreadyRecorded(shippingRef(refundId))) {
            log.warn("LedgerService: shipping REFUND_REVERSAL already recorded for externalRefundId={}; skipping", refundId);
            return;
        }
        reverseShippingEntries(order, brandId, BigDecimal.ONE, refundId);
    }

    /**
     * Reverses ORDER_PAYMENT entries for one brand at the given fraction — the product/commission
     * side of a refund. Never touches SHIPPING_REVENUE entries; see {@link #reverseShippingEntries}.
     */
    private void reverseProductEntries(Order order, Long brandId, BigDecimal fraction, String externalRefundId) {
        List<OrderItem> items = unreversedItemsOf(order, brandId);
        if (items.isEmpty()) {
            log.warn("LedgerService: no order items for brand {} on order {} — nothing to reverse (product)",
                    brandId, order.getId());
            return;
        }
        List<LedgerEntry> originals = ledgerRepository
                .findActivePaymentEntriesByOrderAndBrand(order.getId(), brandId);

        List<Split> amounts = new ArrayList<>();
        List<BigDecimal> rates = new ArrayList<>();
        for (OrderItem item : items) {
            BigDecimal rate = item.getCommissionRate() != null ? item.getCommissionRate() : resolveBrandRate(brandId);
            BigDecimal fee = item.getCommissionNet() != null
                    ? item.getCommissionNet()
                    : (item.getPlatformFeeAmount() != null
                        ? item.getPlatformFeeAmount()
                        : item.getLineTotal().multiply(rate).setScale(2, RoundingMode.HALF_UP));
            BigDecimal payout = item.getBrandPayoutAmount() != null
                    ? item.getBrandPayoutAmount()
                    : item.getLineTotal().subtract(fee);
            amounts.add(new Split(fee, nz(item.getCommissionVat()), payout));
            rates.add(rate);
        }

        List<Split> portions = allocate(amounts, fraction);
        Split reversed = Split.ZERO;
        for (int i = 0; i < items.size(); i++) {
            LedgerEntry original = originalOf(originals, items.get(i).getId());
            saveReversal(order, brandId,
                    reversalRow(items.get(i).getId(), portions.get(i), rates.get(i), original, externalRefundId));
            reversed = reversed.plus(portions.get(i));
        }
        log.info("LedgerService: reversed {} product entries for orderId={} brandId={} amount={}",
                items.size(), order.getId(), brandId, reversed.payout());
    }

    /**
     * Reverses SHIPPING_REVENUE entries for one brand at the given fraction. Called only from the
     * order-wide refund path — see this method group's javadoc for why the per-brand return path
     * never calls this.
     */
    private void reverseShippingEntries(Order order, Long brandId, BigDecimal fraction, String externalRefundId) {
        List<LedgerEntry> originals = ledgerRepository.findActiveShippingEntriesByOrderAndBrand(order.getId(), brandId);
        if (originals.isEmpty()) return;

        List<Split> amounts = originals.stream()
                .map(o -> new Split(BigDecimal.ZERO, BigDecimal.ZERO, o.getBrandPayout()))
                .toList();
        List<Split> portions = allocate(amounts, fraction);
        for (int i = 0; i < originals.size(); i++) {
            Split portion = portions.get(i);
            if (portion.payout().signum() == 0) continue;

            saveReversal(order, brandId,
                    reversalRow(null, portion, BigDecimal.ZERO, originals.get(i), shippingRef(externalRefundId)));
            log.info("LedgerService: reversed shipping entry for orderId={} brandId={} amount={}",
                    order.getId(), brandId, portion.payout());
        }
    }

    /**
     * Running-sum rounding: row i = round(cumsum[0..i] x f) - round(cumsum[0..i-1] x f), per component.
     * The rows sum exactly to round(total x f) and, for non-negative inputs, no row flips sign.
     */
    static List<Split> allocate(List<Split> amounts, BigDecimal fraction) {
        List<Split> rows = new ArrayList<>();
        Split cumulative = Split.ZERO;
        Split roundedBefore = Split.ZERO;
        for (Split amount : amounts) {
            cumulative = cumulative.plus(amount);
            Split rounded = cumulative.times(fraction);
            rows.add(new Split(rounded.net().subtract(roundedBefore.net()),
                    rounded.vat().subtract(roundedBefore.vat()),
                    rounded.payout().subtract(roundedBefore.payout())));
            roundedBefore = rounded;
        }
        return rows;
    }

    private LedgerEntry.LedgerEntryBuilder reversalRow(Long orderItemId, Split s, BigDecimal rate,
                                                       LedgerEntry original, String externalRefId) {
        return LedgerEntry.builder()
                .orderItemId(orderItemId)
                .totalAmount(s.total().negate())
                .platformFee(s.net().negate())
                .brandPayout(s.payout().negate())
                .commissionNet(s.net().negate())
                .commissionVat(s.vat().negate())
                .commissionRate(rate)
                .reversalOfEntryId(original == null ? null : original.getId())
                .externalReferenceId(externalRefId);
    }

    // The ":SHIPPING" suffix is load-bearing: LedgerRepository.existsShippingReversal,
    // sumAvailableShippingForBrand and sumAvailableProductForBrand match on it; changing it breaks
    // the payout split. Replacing it with an explicit type is ISS-0052.
    private static String shippingRef(String externalRefundId) {
        return externalRefundId + ":SHIPPING";
    }

    /**
     * Completes the builder with the invariant REFUND_REVERSAL fields (order, brand, currency, type),
     * saves it and debits the brand where the order's money sits (ISS-0040).
     * Revenue still held: the reversal joins the hold (PENDING_RELEASE, same date) so the release
     * job nets it, and the debit comes from pendingBalance. Otherwise it is REVERSED and the debit
     * skips pendingBalance, which holds other orders' money.
     */
    private void saveReversal(Order order, Long brandId, LedgerEntry.LedgerEntryBuilder builder) {
        Optional<LocalDateTime> heldUntil = ledgerRepository.findHeldRevenueEligibleAt(order.getId(), brandId);
        builder.orderId(order.getId()).brandPartnerId(brandId).currency(order.getCurrency())
                .entryType(LedgerEntryType.REFUND_REVERSAL).movedToAvailable(false).bookingDate(bookingDate());
        if (heldUntil.isPresent()) {
            builder.status(LedgerEntryStatus.PENDING_RELEASE).payoutEligibleAt(heldUntil.get());
        } else {
            builder.status(LedgerEntryStatus.REVERSED).payoutEligibleAt(LocalDateTime.now());
        }
        LedgerEntry saved = ledgerRepository.save(builder.build());
        applyBrandDebit(brandId, saved.getBrandPayout().negate(), heldUntil.isPresent());
    }

    /** Debits {@code amount}: pendingBalance (only if {@code held}) → payoutBalance → outstandingDebt. */
    private void applyBrandDebit(Long brandId, BigDecimal amount, boolean held) {
        BrandEconomics eco = economicsOf(brandId, "record REFUND_REVERSAL");
        BigDecimal debt = eco.debit(amount, held);
        if (debt.signum() > 0) {
            log.warn("LedgerService: brand {} incurred debt of {}", brandId, debt);
        }
        brandEconomicsRepository.save(eco);
    }

    private BrandEconomics economicsOf(Long brandId, String action) {
        return brandEconomicsRepository.findByBrandPartner_Id(brandId)
                .orElseThrow(() -> new IllegalStateException(
                        "BrandEconomics missing for brand " + brandId + " — cannot " + action));
    }

    private BigDecimal fractionOf(BigDecimal amount, BigDecimal basis) {
        if (basis.signum() == 0) return BigDecimal.ZERO;
        BigDecimal fraction = amount.divide(basis, 6, RoundingMode.HALF_UP);
        if (fraction.compareTo(BigDecimal.ONE) > 0) {
            log.warn("LedgerService: refund {} exceeds basis {} — capping fraction at 1.0", amount, basis);
            return BigDecimal.ONE;
        }
        return fraction;
    }

    /**
     * A brand's items whose product entries are not yet reversed. A cancellation-settled item was
     * already reversed exactly by {@link #recordItemCancellationReversal}; the order-wide pro-rata sum
     * ({@link #reverseProductEntries}) must skip it (spec D22).
     */
    private List<OrderItem> unreversedItemsOf(Order order, Long brandId) {
        return order.getItems().stream()
                .filter(i -> brandId.equals(i.getBrandId()) && !i.isCancellationSettled())
                .toList();
    }

    /** The original row of this order item, or null (legacy rows without an item link). */
    private static LedgerEntry originalOf(List<LedgerEntry> originals, Long orderItemId) {
        return originals.stream()
                .filter(o -> orderItemId != null && orderItemId.equals(o.getOrderItemId()))
                .findFirst().orElse(null);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v != null ? v : BigDecimal.ZERO;
    }

    /**
     * Records a completed bank transfer to a brand.
     *
     * netAmount      — what was actually wired to the brand's bank account.
     * debtAbsorbed   — portion of payoutBalance kept by the platform to offset outstandingDebt.
     *                  Pass ZERO when there is no outstanding debt.
     *
     * Together they clear the full payoutBalance: payoutBalance -= (netAmount + debtAbsorbed).
     * Idempotent — safe to call multiple times with the same externalPayoutId.
     */
    @Transactional
    public void recordPayoutTransfer(Long brandPartnerId, BigDecimal netAmount,
                                     BigDecimal debtAbsorbed, String externalPayoutId) {
        if (ledgerRepository.existsByExternalReferenceIdAndEntryType(externalPayoutId, LedgerEntryType.PAYOUT_TRANSFER)) {
            log.warn("LedgerService: PAYOUT_TRANSFER already recorded for {}; skipping", externalPayoutId);
            return;
        }

        LedgerEntry entry = LedgerEntry.builder()
                .brandPartnerId(brandPartnerId)
                .totalAmount(netAmount)
                .platformFee(BigDecimal.ZERO)
                .brandPayout(netAmount)
                .commissionRate(BigDecimal.ZERO)
                .currency("EUR")
                .entryType(LedgerEntryType.PAYOUT_TRANSFER)
                .bookingDate(bookingDate())
                .status(LedgerEntryStatus.PAID_OUT)
                .payoutEligibleAt(LocalDateTime.now())
                .movedToAvailable(true)
                .externalReferenceId(externalPayoutId)
                .build();

        ledgerRepository.save(entry);

        BrandEconomics ecoP = economicsOf(brandPartnerId, "record PAYOUT_TRANSFER");
        ecoP.recordTransfer(netAmount, debtAbsorbed);
        if (debtAbsorbed.compareTo(BigDecimal.ZERO) > 0) {
            log.info("LedgerService: absorbed debt={} for brand {} on payout {}", debtAbsorbed, brandPartnerId, externalPayoutId);
        }
        brandEconomicsRepository.save(ecoP);

        log.info("LedgerService: PAYOUT_TRANSFER net={} debtAbsorbed={} brand={} ref={}", netAmount, debtAbsorbed, brandPartnerId, externalPayoutId);
    }

    /**
     * Moves PENDING_RELEASE entries past their hold window to AVAILABLE,
     * shifting pendingBalance → payoutBalance in BrandEconomics.
     * Outstanding debt is absorbed before adding to payoutBalance.
     */
    @Transactional
    public void releasePendingBalances() {
        List<LedgerEntry> releasable = ledgerRepository.findReleasableEntries(LocalDateTime.now());
        if (releasable.isEmpty()) {
            log.debug("PayoutRelease: no entries to release");
            return;
        }

        Map<Long, BigDecimal> brandReleaseAmount = new HashMap<>();
        for (LedgerEntry entry : releasable) {
            brandReleaseAmount.merge(entry.getBrandPartnerId(), entry.getBrandPayout(), BigDecimal::add);
        }

        for (Map.Entry<Long, BigDecimal> e : brandReleaseAmount.entrySet()) {
            Long relBrandId = e.getKey();
            BrandEconomics eco = economicsOf(relBrandId, "release pending balance");
            BigDecimal newPending = eco.getPendingBalance().subtract(e.getValue());
            if (newPending.signum() < 0) {
                log.warn("PayoutRelease: pendingBalance for brand {} would go below zero by {}; clipped",
                        relBrandId, newPending.negate());
            }
            BigDecimal absorbed = eco.releaseHeld(e.getValue());
            if (absorbed.signum() > 0) {
                log.info("PayoutRelease: absorbed {} of debt for brand {}", absorbed, relBrandId);
            }
            brandEconomicsRepository.save(eco);
        }

        List<Long> ids = releasable.stream().map(LedgerEntry::getId).collect(Collectors.toList());
        ledgerRepository.markAsAvailable(ids);

        log.info("PayoutRelease: released {} entries across {} brand(s)", releasable.size(), brandReleaseAmount.size());
    }

    private BigDecimal resolveBrandRate(Long brandId) {
        return brandEconomicsRepository.findByBrandPartner_Id(brandId)
                .map(BrandEconomics::getDefaultCommissionRate)
                .filter(r -> r != null && r.compareTo(BigDecimal.ZERO) > 0)
                .orElse(globalCommissionRate);
    }

    private LocalDate bookingDate() {
        return LocalDate.now(clock.withZone(BerlinMonths.BERLIN));
    }
}
