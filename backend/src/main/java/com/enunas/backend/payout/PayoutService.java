package com.enunas.backend.payout;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandStatus;
import com.enunas.backend.brandpartner.brandeconomics.BrandEconomics;
import com.enunas.backend.brandpartner.brandeconomics.BrandEconomicsRepository;
import com.enunas.backend.brandpartner.brandpayoutprofile.BrandPayoutProfile;
import com.enunas.backend.brandpartner.brandpayoutprofile.BrandPayoutProfileRepository;
import com.enunas.backend.ledger.LedgerRepository;
import com.enunas.backend.ledger.LedgerService;
import com.enunas.backend.payout.dto.MarkAsPaidDto;
import com.enunas.backend.payout.dto.PayoutDashboardDto;
import com.enunas.backend.payout.dto.PayoutResponseDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class PayoutService {

    private final PayoutRepository payoutRepository;
    private final BrandEconomicsRepository brandEconomicsRepository;
    private final BrandPayoutProfileRepository brandPayoutProfileRepository;
    private final LedgerService ledgerService;
    private final LedgerRepository ledgerRepository;
    private final TransactionTemplate transactionTemplate;

    // ===== Generation =====

    /**
     * Generates PENDING payout records for every brand that has an AVAILABLE balance
     * and a configured payout profile. Debt is netted off before the payout amount is set.
     *
     * The net amount is split into up to two Payout rows — REVENUE (product/commission-side)
     * and SHIPPING — so the brand receives two separate bank transfers it can reconcile
     * independently, instead of one lump sum mixing merchandise proceeds with shipping money
     * collected on its behalf. The split ratio comes from the brand's AVAILABLE-status ledger
     * entries grouped by entry type (the same money this payout is drawn from); debt is then
     * absorbed proportionally across both, so no single stream is unfairly drained by a refund
     * or chargeback unrelated to it.
     *
     * Brands already holding a PENDING or APPROVED payout are skipped — idempotent.
     * Each brand has its own transaction: when a parallel call creates a brand's payouts first, the unique
     * index refuses ours and the other brands go on. The same holds for any other error at one brand.
     * Brands with no payout profile are skipped with a warning.
     * Brands whose available balance is fully consumed by outstanding debt get no payout
     * (they will show in the dashboard as negative-balance warnings instead).
     */
    public GenerationRun runGeneration() {
        GenerationRun run = new GenerationRun(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());

        for (var brand : brandEconomicsRepository.findAllBrands()) {
            Long brandId = brand.getId();
            String label = "%s (Nr. %d)".formatted(brand.getBrandName(), brandId);
            try {
                BrandResult result = transactionTemplate.execute(tx -> generateForBrand(brandId));
                run.created().addAll(result.created());
                if (result.skipReason() != null) {
                    run.skipped().add(label + ": " + result.skipReason());
                }
            } catch (RuntimeException e) {
                if (e instanceof DataIntegrityViolationException d
                        && String.valueOf(d.getMostSpecificCause().getMessage()).contains("uq_payout_open")) {
                    log.warn("generatePayouts: brand {} got its payouts from a parallel call — skipping", brandId);
                    run.collided().add(label);
                } else {
                    log.error("generatePayouts: brand {} failed — going on with the next brand", brandId, e);
                    run.failed().add(label);
                }
            }
        }

        log.info("generatePayouts: {} payout record(s) created", run.created().size());
        return run;
    }

    /** The admin's button. 409 when a brand failed, or when a parallel call created everything. */
    public List<PayoutResponseDto> generatePayouts() {
        GenerationRun run = runGeneration();
        if (!run.failed().isEmpty()) {
            throw new IllegalStateException("Fehler bei: " + String.join(", ", run.failed())
                    + ". Die anderen Marken wurden bearbeitet. Bitte die Liste neu laden.");
        }
        if (!run.collided().isEmpty() && run.created().isEmpty()) {
            throw new IllegalStateException(
                    "Die Auszahlungen werden gerade schon erstellt. Bitte die Liste neu laden.");
        }
        return run.created().stream().map(PayoutResponseDto::from).toList();
    }

    /** Brands are named "Name (Nr. id)"; {@code skipped} adds the reason and holds only brands with a balance. */
    public record GenerationRun(List<Payout> created, List<String> skipped, List<String> collided, List<String> failed) {}

    /** {@code skipReason} is null when payouts were created or the brand has no balance. */
    private record BrandResult(List<Payout> created, String skipReason) {}

    private BrandResult generateForBrand(Long brandId) {
        // Before the balance is read: a payout marked as paid in between would be created again from the old balance.
        boolean hasOpenPayout = payoutRepository.existsByBrandPartnerIdAndStatusIn(
                brandId, List.of(PayoutStatus.PENDING, PayoutStatus.APPROVED));
        BrandEconomics eco = brandEconomicsRepository.findByBrandPartner_Id(brandId).orElseThrow();
        BrandPartner brand = eco.getBrandPartner();
        List<Payout> created = new ArrayList<>();
        BigDecimal available = eco.getPayoutBalance();
        boolean hasBalance = available.compareTo(BigDecimal.ZERO) > 0;

        if (brand.getStatus() != BrandStatus.ACTIVE) {
            log.debug("generatePayouts: brand {} status={} — skipping", brandId, brand.getStatus());
            return new BrandResult(created, hasBalance ? "Marke ist nicht aktiv" : null);
        }

        if (hasOpenPayout) {
            log.warn("generatePayouts: brand {} already has open payout — skipping", brandId);
            return new BrandResult(created, hasBalance ? "offene Auszahlung" : null);
        }

        if (!hasBalance) {
            return new BrandResult(created, null);
        }

        BrandPayoutProfile profile = brandPayoutProfileRepository.findByBrandPartner_Id(brandId).orElse(null);
        if (profile == null) {
            log.warn("generatePayouts: brand {} has payoutBalance={} but no payout profile", brandId, available);
            return new BrandResult(created, "kein Auszahlungsprofil");
        }

        BigDecimal debt         = eco.getOutstandingDebt();
        BigDecimal debtAbsorbed = debt.min(available).setScale(2, RoundingMode.HALF_UP);
        BigDecimal netAmount    = available.subtract(debtAbsorbed).setScale(2, RoundingMode.HALF_UP);

        if (netAmount.compareTo(BigDecimal.ZERO) <= 0) {
            log.warn("generatePayouts: brand {} available={} fully consumed by debt={} — no payout generated",
                    brandId, available, debt);
            return new BrandResult(created, "Guthaben durch Schulden aufgebraucht");
        }

        BigDecimal grossShipping = ledgerRepository.sumAvailableShippingForBrand(brandId).orElse(BigDecimal.ZERO);
        BigDecimal grossProduct  = ledgerRepository.sumAvailableProductForBrand(brandId).orElse(BigDecimal.ZERO);
        BigDecimal grossTotal    = grossShipping.add(grossProduct);

        // Shipping's share of the net amount (and of debt absorption), by the same ratio it
        // has in the raw available balance. Revenue gets the remainder rather than its own
        // ratio-based calculation, so the two rows always sum exactly to netAmount/debtAbsorbed
        // with no rounding drift. grossTotal <= 0 shouldn't happen (netAmount > 0 implies some
        // AVAILABLE money exists) but falls back to an all-REVENUE payout rather than dividing
        // by zero.
        BigDecimal shippingRatio = grossTotal.compareTo(BigDecimal.ZERO) > 0
                ? grossShipping.divide(grossTotal, 10, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        BigDecimal shippingAmount       = netAmount.multiply(shippingRatio).setScale(2, RoundingMode.HALF_UP);
        BigDecimal revenueAmount        = netAmount.subtract(shippingAmount);
        BigDecimal shippingDebtAbsorbed = debtAbsorbed.multiply(shippingRatio).setScale(2, RoundingMode.HALF_UP);
        BigDecimal revenueDebtAbsorbed  = debtAbsorbed.subtract(shippingDebtAbsorbed);

        if (revenueAmount.compareTo(BigDecimal.ZERO) > 0) {
            created.add(payoutRepository.save(buildPayout(
                    brandId, PayoutType.REVENUE, revenueAmount, revenueDebtAbsorbed, profile)));
        }
        if (shippingAmount.compareTo(BigDecimal.ZERO) > 0) {
            created.add(payoutRepository.save(buildPayout(
                    brandId, PayoutType.SHIPPING, shippingAmount, shippingDebtAbsorbed, profile)));
        }
        log.info("generatePayouts: brand={} revenue={} shipping={} debtAbsorbed={} (revenue={}/shipping={})",
                brandId, revenueAmount, shippingAmount, debtAbsorbed, revenueDebtAbsorbed, shippingDebtAbsorbed);
        return new BrandResult(created, null);
    }

    private Payout buildPayout(Long brandId, PayoutType type, BigDecimal amount, BigDecimal debtAbsorbed,
                                BrandPayoutProfile profile) {
        return Payout.builder()
                .brandPartnerId(brandId)
                .type(type)
                .amount(amount)
                .debtAbsorbed(debtAbsorbed)
                .status(PayoutStatus.PENDING)
                .iban(profile.getIban())
                .bankAccountHolder(profile.getBankAccountHolder())
                .currency("EUR")
                .build();
    }

    // ===== State transitions =====

    /**
     * Refused when a refund since the generation left less balance than the brand's open payouts need. REVENUE
     * and SHIPPING share one balance, so they are checked together: each paid one takes its part off both sides.
     */
    @Transactional
    public PayoutResponseDto approvePayout(Long payoutId, String adminEmail) {
        Payout payout = findByIdForUpdate(payoutId);
        if (payout.getStatus() != PayoutStatus.PENDING) {
            throw new IllegalStateException("Only PENDING payouts can be approved. Current: " + payout.getStatus());
        }
        BigDecimal balance = brandEconomicsRepository.findByBrandPartner_Id(payout.getBrandPartnerId())
                .map(BrandEconomics::getPayoutBalance).orElse(BigDecimal.ZERO);
        if (payoutRepository.sumOpenForBrand(payout.getBrandPartnerId()).compareTo(balance) > 0) {
            throw new IllegalStateException("Seit der Erstellung gab es eine Erstattung. "
                    + "Bitte noch nicht überwiesene Auszahlungen dieser Marke stornieren und neu generieren.");
        }
        payout.setStatus(PayoutStatus.APPROVED);
        payout.setApprovedAt(LocalDateTime.now());
        payout.setApprovedByAdminEmail(adminEmail);
        return PayoutResponseDto.from(payoutRepository.save(payout));
    }

    /**
     * Confirms that the bank transfer has been sent.
     * Moves the payout to PAID and records the transfer in the ledger atomically.
     * The externalReference is the bank transfer reference for reconciliation.
     */
    @Transactional
    public PayoutResponseDto markAsPaid(Long payoutId, MarkAsPaidDto dto, String adminEmail) {
        Payout payout = findByIdForUpdate(payoutId);
        if (payout.getStatus() != PayoutStatus.APPROVED) {
            throw new IllegalStateException("Only APPROVED payouts can be marked as paid. Current: " + payout.getStatus());
        }
        if (payoutRepository.findByExternalReference(dto.getExternalReference())
                .filter(p -> !p.getId().equals(payoutId)).isPresent()) {
            throw new IllegalArgumentException("External reference already used: " + dto.getExternalReference());
        }

        payout.setStatus(PayoutStatus.PAID);
        payout.setPaidAt(LocalDateTime.now());
        payout.setPaidByAdminEmail(adminEmail);
        payout.setExternalReference(dto.getExternalReference());
        payoutRepository.save(payout);

        ledgerService.recordPayoutTransfer(
                payout.getBrandPartnerId(),
                payout.getAmount(),
                payout.getDebtAbsorbed(),
                dto.getExternalReference());

        return PayoutResponseDto.from(payout);
    }

    @Transactional
    public PayoutResponseDto cancelPayout(Long payoutId) {
        Payout payout = findByIdForUpdate(payoutId);
        if (payout.getStatus() == PayoutStatus.PAID) {
            throw new IllegalStateException("PAID payouts cannot be cancelled");
        }
        payout.setStatus(PayoutStatus.CANCELLED);
        return PayoutResponseDto.from(payoutRepository.save(payout));
    }

    // ===== Queries =====

    @Transactional(readOnly = true)
    public Page<PayoutResponseDto> listPayouts(Pageable pageable) {
        return payoutRepository.findAllByOrderByCreatedAtDesc(pageable).map(PayoutResponseDto::from);
    }

    @Transactional(readOnly = true)
    public Page<PayoutResponseDto> listPayoutsByStatus(PayoutStatus status, Pageable pageable) {
        return payoutRepository.findByStatusOrderByCreatedAtDesc(status, pageable).map(PayoutResponseDto::from);
    }

    @Transactional(readOnly = true)
    public PayoutResponseDto getById(Long payoutId) {
        return PayoutResponseDto.from(findById(payoutId));
    }

    @Transactional(readOnly = true)
    public List<PayoutResponseDto> getPayoutsForBrand(Long brandId) {
        return payoutRepository.findByBrandPartnerIdOrderByCreatedAtDesc(brandId)
                .stream().map(PayoutResponseDto::from).toList();
    }

    // ===== Dashboard =====

    @Transactional(readOnly = true)
    public PayoutDashboardDto getDashboard() {
        long pendingCount   = payoutRepository.countByStatus(PayoutStatus.PENDING);
        BigDecimal pendingTotal = payoutRepository.sumAmountByStatus(PayoutStatus.PENDING);

        long approvedCount  = payoutRepository.countByStatus(PayoutStatus.APPROVED);
        BigDecimal approvedTotal = payoutRepository.sumAmountByStatus(PayoutStatus.APPROVED);

        long paidCount      = payoutRepository.countByStatus(PayoutStatus.PAID);
        BigDecimal paidTotal = payoutRepository.sumAmountByStatus(PayoutStatus.PAID);

        List<PayoutDashboardDto.NegativeBalanceBrand> negativeBrands =
                brandEconomicsRepository.findBrandsWithOutstandingDebt().stream()
                        .map(eco -> new PayoutDashboardDto.NegativeBalanceBrand(
                                eco.getBrandPartner().getId(),
                                eco.getOutstandingDebt(),
                                eco.getPayoutBalance()))
                        .toList();

        return new PayoutDashboardDto(
                pendingCount, pendingTotal,
                approvedCount, approvedTotal,
                paidCount, paidTotal,
                negativeBrands);
    }

    // ===== Helpers =====

    private Payout findByIdForUpdate(Long id) {
        return payoutRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new IllegalArgumentException("Payout not found: " + id));
    }

    private Payout findById(Long id) {
        return payoutRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Payout not found: " + id));
    }
}
