package com.enunas.backend.ledger;

import com.enunas.backend.brandpartner.brandeconomics.BrandEconomicsRepository;
import com.enunas.backend.user.EmailService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Collection;

/** Tells the admin when a booking leaves a brand owing Enunas money. */
@Slf4j
@Component
public class NegativeBalanceAlert {

    private final BrandEconomicsRepository economicsRepository;
    private final EmailService emailService;
    private final String adminEmail;

    public NegativeBalanceAlert(BrandEconomicsRepository economicsRepository, EmailService emailService,
                                @Value("${admin.email}") String adminEmail) {
        this.economicsRepository = economicsRepository;
        this.emailService = emailService;
        this.adminEmail = adminEmail;
    }

    /**
     * Mails the admin once per brand who owes Enunas money after the booking. A failed mail is logged only: the
     * booking it reports on is already done and must not be relabelled.
     *
     * @param reason what led to the booking, e.g. "dem Chargeback chb_1 (Bestellung EN-1)"
     */
    public void check(Collection<Long> brandIds, String reason) {
        try {
            for (Long brandId : brandIds) {
                economicsRepository.findByBrandPartner_Id(brandId)
                        .filter(eco -> eco.getOutstandingDebt().signum() > 0)
                        .ifPresent(eco -> emailService.sendPlainTextEmail(adminEmail,
                                "Enunas: Chargeback – Brand-Guthaben negativ",
                                "Brand %d schuldet Enunas nach %s noch %s EUR."
                                        .formatted(brandId, reason, eco.getOutstandingDebt())));
            }
        } catch (RuntimeException e) {
            log.error("CHARGEBACK_NEGATIVE_BALANCE_MAIL_FAILED: {}", e.getMessage());
        }
    }
}
