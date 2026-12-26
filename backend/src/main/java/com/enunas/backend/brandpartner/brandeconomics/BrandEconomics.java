package com.enunas.backend.brandpartner.brandeconomics;

import com.enunas.backend.brandpartner.BrandPartner;
import jakarta.persistence.*;
import lombok.*;
import jakarta.persistence.Version;

import java.math.BigDecimal;

@Entity
@Table(name = "brand_economics")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BrandEconomics {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    private Long version;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "brand_id", nullable = false, unique = true)
    private BrandPartner brandPartner;

    @Builder.Default
    private BigDecimal defaultCommissionRate = BigDecimal.ZERO;

    @Builder.Default
    @Setter(AccessLevel.NONE)
    private BigDecimal payoutBalance = BigDecimal.ZERO;

    @Builder.Default
    @Setter(AccessLevel.NONE)
    private BigDecimal lifetimeRevenue = BigDecimal.ZERO;

    // Earned but within hold window — not yet eligible for payout.
    @Builder.Default
    @Setter(AccessLevel.NONE)
    private BigDecimal pendingBalance = BigDecimal.ZERO;

    // Cumulative amount transferred out to the brand.
    @Builder.Default
    @Setter(AccessLevel.NONE)
    private BigDecimal paidOutTotal = BigDecimal.ZERO;

    // Refund amount that exceeded pendingBalance + payoutBalance (brand owes platform).
    @Builder.Default
    @Setter(AccessLevel.NONE)
    private BigDecimal outstandingDebt = BigDecimal.ZERO;

    /** New sale inside the hold window. */
    public void creditHeld(BigDecimal amount) {
        pendingBalance = pendingBalance.add(amount);
        lifetimeRevenue = lifetimeRevenue.add(amount);
    }

    /** Debits {@code amount}: pendingBalance (only if {@code held}) → payoutBalance → outstandingDebt. Returns the part that became debt. */
    public BigDecimal debit(BigDecimal amount, boolean held) {
        BigDecimal remaining = amount;
        if (held && pendingBalance.signum() > 0) {
            BigDecimal fromPending = remaining.min(pendingBalance);
            pendingBalance = pendingBalance.subtract(fromPending);
            remaining = remaining.subtract(fromPending);
        }
        if (remaining.signum() > 0 && payoutBalance.signum() > 0) {
            BigDecimal fromAvailable = remaining.min(payoutBalance);
            payoutBalance = payoutBalance.subtract(fromAvailable);
            remaining = remaining.subtract(fromAvailable);
        }
        if (remaining.signum() > 0) {
            outstandingDebt = outstandingDebt.add(remaining);
            return remaining;
        }
        return BigDecimal.ZERO;
    }

    /** Hold ended for {@code amount}: debt is absorbed first, the rest becomes payable; pending is clipped at 0. Returns the debt absorbed. */
    public BigDecimal releaseHeld(BigDecimal amount) {
        BigDecimal absorbed = outstandingDebt.signum() > 0 ? amount.min(outstandingDebt) : BigDecimal.ZERO;
        outstandingDebt = outstandingDebt.subtract(absorbed);
        pendingBalance = pendingBalance.subtract(amount).max(BigDecimal.ZERO);
        payoutBalance = payoutBalance.add(amount.subtract(absorbed));
        return absorbed;
    }

    /**
     * Money sent to the brand ({@code net}) plus debt settled from it ({@code debtAbsorbed}). Balance minus debt
     * always falls by exactly {@code net}: what the balance no longer covers becomes debt, and debt that is
     * already gone stays on the balance.
     */
    public void recordTransfer(BigDecimal net, BigDecimal debtAbsorbed) {
        paidOutTotal = paidOutTotal.add(net);
        payoutBalance = payoutBalance.subtract(net).subtract(debtAbsorbed);
        outstandingDebt = outstandingDebt.subtract(debtAbsorbed);
        if (payoutBalance.signum() < 0) {
            outstandingDebt = outstandingDebt.subtract(payoutBalance);
            payoutBalance = BigDecimal.ZERO;
        }
        if (outstandingDebt.signum() < 0) {
            payoutBalance = payoutBalance.subtract(outstandingDebt);
            outstandingDebt = BigDecimal.ZERO;
        }
    }

    /** Overwrites all five figures with values recomputed from the ledger. */
    public void resetTo(BigDecimal lifetimeRevenue, BigDecimal paidOutTotal, BigDecimal pendingBalance,
                        BigDecimal payoutBalance, BigDecimal outstandingDebt) {
        this.lifetimeRevenue = lifetimeRevenue;
        this.paidOutTotal = paidOutTotal;
        this.pendingBalance = pendingBalance;
        this.payoutBalance = payoutBalance;
        this.outstandingDebt = outstandingDebt;
    }
}
