package com.enunas.backend.order;

import com.enunas.backend.user.EmailService;
import com.enunas.backend.withdrawal.WithdrawalDeclarationRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import java.util.stream.Collectors;

/**
 * The founder's personal plain-text thank-you: at most once per customer, the day after their first
 * paid order, only during Berlin daytime, and only while what it says is still true.
 *
 * <p>Sending is deliberately not {@code @Transactional}: each note is claimed and committed, mailed
 * with no transaction open, then marked sent. A failed send releases the claim for the next run. If
 * the app dies in between, the note stays claimed and is not resent (see V44).
 */
@Slf4j
@Service
public class FounderNoteService {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final String SUBJECT = "Danke für dein Vertrauen";
    private static final Duration RETRY_AFTER = Duration.ofHours(1);
    /**
     * Counted from the first planned send time. Past it the note is dropped: bounds retries to a bad
     * address, and a very late one reads wrong.
     */
    private static final Duration GIVE_UP_AFTER = Duration.ofDays(3);
    /** The mail says a parcel is being prepared and the customer is waiting for it. */
    private static final Set<OrderStatus> AWAITING_PARCEL =
            EnumSet.of(OrderStatus.PAID, OrderStatus.PARTIALLY_SHIPPED);

    private record Mail(String to, String content) {}

    private final FounderNoteRepository noteRepository;
    private final OrderRepository orderRepository;
    private final OrderShipmentRepository shipmentRepository;
    private final WithdrawalDeclarationRepository withdrawalRepository;
    private final EmailService emailService;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final String frontendBaseUrl;

    public FounderNoteService(FounderNoteRepository noteRepository, OrderRepository orderRepository,
                              OrderShipmentRepository shipmentRepository,
                              WithdrawalDeclarationRepository withdrawalRepository, EmailService emailService,
                              Clock clock, TransactionTemplate transactionTemplate,
                              @Value("${app.frontend.base-url}") String frontendBaseUrl) {
        this.noteRepository = noteRepository;
        this.orderRepository = orderRepository;
        this.shipmentRepository = shipmentRepository;
        this.withdrawalRepository = withdrawalRepository;
        this.emailService = emailService;
        this.clock = clock;
        this.tx = transactionTemplate;
        this.frontendBaseUrl = frontendBaseUrl;
    }

    /** Call inside the transaction that turns {@code order} PAID; a no-op unless it is the buyer's first. */
    public void schedule(Order order) {
        Long buyerId = order.getBuyer().getId();
        if (!orderRepository.hasOtherPaidOrder(buyerId, order.getId(), OrderStatus.PAID_ORDER_STATUSES)) {
            LocalDateTime sendAt = sendTimeAfter(clock.instant(), ThreadLocalRandom.current());
            noteRepository.schedule(buyerId, sendAt, sendAt.plus(GIVE_UP_AFTER));
        }
    }

    /** Every minute, so each note leaves at its own time rather than on the hour. */
    @Scheduled(cron = "0 * * * * *", zone = "Europe/Berlin")
    public void sendDueNotes() {
        int hour = clock.instant().atZone(BERLIN).getHour();
        if (hour < 9 || hour >= 20) {
            return;
        }
        for (Long buyerId : noteRepository.findDueBuyerIds(LocalDateTime.now(clock))) {
            try {
                send(buyerId);
            } catch (Exception ex) {
                log.error("EMAIL_DELIVERY_FAILURE type=founder-note buyer={}", buyerId, ex);
            }
        }
    }

    private void send(Long buyerId) {
        Mail mail = tx.execute(status -> prepareAndClaim(buyerId));
        if (mail == null) {
            return;
        }
        try {
            emailService.sendPlainTextEmail(mail.to(), SUBJECT, mail.content());
        } catch (RuntimeException sendFailure) {
            try {
                // Whole minutes, so the run an hour from now finds it due.
                LocalDateTime retryAt = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MINUTES).plus(RETRY_AFTER);
                tx.executeWithoutResult(status -> noteRepository.release(buyerId, retryAt));
            } catch (RuntimeException releaseFailure) {
                // The note stays claimed. Report why the send failed, with this attached.
                sendFailure.addSuppressed(releaseFailure);
            }
            throw sendFailure;
        }
        try {
            tx.executeWithoutResult(status -> noteRepository.markSent(buyerId, LocalDateTime.now(clock)));
            log.info("Founder note sent to buyer {}", buyerId);
        } catch (RuntimeException ex) {
            log.error("FOUNDER_NOTE_STATUS_NOT_SAVED buyer={}: mail sent, status not saved; do not resend",
                    buyerId, ex);
        }
    }

    /** Null when there is nothing true to say right now, or another run owns this note. */
    private Mail prepareAndClaim(Long buyerId) {
        // The buyer's oldest order the text is true for. Finding none leaves the note unclaimed:
        // an escalated order can still come back to PAID.
        Optional<Mail> mail = orderRepository
                .findByBuyer_IdAndStatusInOrderByCreatedAtAscIdAsc(buyerId, AWAITING_PARCEL).stream()
                .flatMap(order -> mailAbout(order).stream())
                .findFirst();
        return mail.isPresent() && noteRepository.claim(buyerId, LocalDateTime.now(clock)) == 1
                ? mail.get() : null;
    }

    /** Empty when no brand is still preparing anything of this order. */
    private Optional<Mail> mailAbout(Order order) {
        List<String> brands = brandsStillPreparing(order);
        if (brands.isEmpty()) {
            return Optional.empty();
        }
        ShippingAddress address = order.getShippingAddress();
        return Optional.of(new Mail(order.getBuyer().getEmail(),
                text(address == null ? null : address.getFirstName(), brands, frontendBaseUrl)));
    }

    /**
     * Brands with an item still to be shipped that the customer has not withdrawn, and whose parcel has
     * neither left nor hit a problem.
     */
    private List<String> brandsStillPreparing(Order order) {
        List<OrderShipment> shipments = shipmentRepository.findByOrder_IdOrderByIdAsc(order.getId());
        Set<Long> done = shipments.stream()
                .filter(s -> s.getStatus() != ShipmentStatus.AWAITING_SHIPMENT)
                .map(s -> s.getBrand().getId())
                .collect(Collectors.toSet());
        OrderFulfilment fulfilment = OrderFulfilment.of(order,
                withdrawalRepository.findWithdrawnItemIds(order.getId()), shipments);
        // Snapshot name first; older rows without one still resolve through the product's brand.
        return fulfilment.notWithdrawn().stream()
                .filter(i -> !done.contains(i.getBrandId()))
                .map(i -> i.getBrandSnapshotName() != null ? i.getBrandSnapshotName()
                        : i.getVariant().getProduct().getBrand().getBrandName())
                .distinct().toList();
    }

    /**
     * The next Berlin day, some time from 11:01 to 17:59, never on a multiple of five minutes — so it
     * reads like someone sat down to write it, not like a timer. Returned in UTC, like the clock.
     */
    static LocalDateTime sendTimeAfter(Instant paidAt, RandomGenerator random) {
        int hour = random.nextInt(11, 18);
        int minute = 5 * random.nextInt(12) + random.nextInt(1, 5);
        Instant sendAt = paidAt.atZone(BERLIN).toLocalDate().plusDays(1).atTime(hour, minute)
                .atZone(BERLIN).toInstant();
        return LocalDateTime.ofInstant(sendAt, ZoneOffset.UTC);
    }

    /** "A kümmert sich"/ "A und B kümmern sich" — the real brand name(s) of the order. */
    private static String brandSentence(List<String> brands) {
        String names = brands.size() == 1 ? brands.get(0)
                : String.join(", ", brands.subList(0, brands.size() - 1)) + " und " + brands.get(brands.size() - 1);
        return names + (brands.size() == 1 ? " kümmert" : " kümmern") + " sich";
    }

    static String text(String firstName, List<String> brands, String baseUrl) {
        String name = firstName == null ? "" : firstName.strip();
        return (name.isEmpty() ? "Hey," : "Hey " + name + ",") + """


                ich wollte mich kurz persönlich bei dir bedanken.

                Ich weiß, dass deine erste Bestellung mehr war als ein Klick auf „Jetzt kaufen“. \
                Du hast einer neuen Plattform vertraut, die noch ganz am Anfang steht. Das \
                bedeutet mir sehr viel.

                Als ich Enunas gestartet habe, hatte ich die Mission, kreative Marken zu stärken und \
                Menschen dabei zu helfen, Mode zu finden, die wirklich zu ihnen passt. Kein Corposlop \
                ohne Bedeutung und ohne Geschichte. Das treibt mich bis heute an. Und jetzt bist du \
                ein Teil dieser Geschichte.

                %s gerade mit viel Sorgfalt um dein Paket.

                Wenn du mir antworten möchtest, schreib mir gern an info@enunas.com. Ich freue \
                mich über jede Nachricht.

                Danke, dass du dabei bist. WE LIIIITTTT :)

                Bleib gesund,
                David
                Gründer, Enunas

                PS: Während du auf deine Bestellung wartest, schau dich gern bei uns um. Vielleicht \
                findest du etwas, das perfekt dazu passt: %s
                """.formatted(brandSentence(brands), baseUrl);
    }
}
