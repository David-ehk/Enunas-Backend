package com.enunas.backend.withdrawal;

import com.enunas.backend.user.EmailService;
import com.enunas.backend.withdrawal.WithdrawalItemDto.Status;
import com.enunas.backend.withdrawal.WithdrawalReceivedEvent.Line;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.util.StringUtils;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Best-effort mails for a received withdrawal. TODO(lawyer): all wording below is a placeholder to be
 * reviewed. An SMTP failure is logged and swallowed; the declaration is already stored.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WithdrawalEmailListener {

    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm 'Uhr'").withZone(ZoneId.of("Europe/Berlin"));

    private final EmailService emailService;

    @Value("${admin.email}")
    private String adminEmail;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onWithdrawalReceived(WithdrawalReceivedEvent e) {
        String when = WHEN.format(e.receivedAt());
        String n = e.orderNumber();
        send("withdrawal-customer", n, e.customerEmail(), () -> emailService.sendPlainTextEmailReliably(
                "withdrawal-customer", n, e.customerEmail(), "Eingangsbestätigung deines Widerrufs", receipt(e, when)));

        e.lines().stream().collect(Collectors.groupingBy(Line::brandName)).forEach((brandName, lines) -> {
            String brandEmail = lines.get(0).brandEmail();
            boolean anyNotShipped = lines.stream().anyMatch(l -> l.status() == Status.NOT_SHIPPED);
            send("withdrawal-brand", n, brandEmail,
                    (anyNotShipped ? "Nicht versenden: Widerruf zu Bestellung " : "Widerruf zu Bestellung ") + n,
                    "Der Kunde hat am " + when + " die folgenden Artikel der Bestellung " + n + " widerrufen:\n"
                            + list(lines, Line::description)
                            + (anyNotShipped ? "\nNoch nicht versendete Artikel bitte NICHT versenden. Falls schon "
                                    + "versendet: bitte sofort die Sendungsnummer eintragen." : ""));
        });

        send("withdrawal-admin", n, adminEmail, "Widerruf eingegangen: Bestellung " + n,
                "Widerruf am " + when + " von " + e.customerEmail() + ":\n"
                        + list(e.lines(), l -> l.description() + " (" + l.brandName() + ", " + switch (l.status()) {
                            case NOT_SHIPPED -> "laut System nicht versendet: beim Brand prüfen, dann in der Widerrufsliste auf Erstatten klicken";
                            case SHIPPED -> "Retoure nach Zustellung anlegen";
                            case DELIVERED -> l.returnOpened() ? "Retoure wurde angelegt"
                                    : "Marke hat schon eine laufende Retoure: die Retoure für diesen Artikel "
                                    + "öffnet sich, sobald die laufende erstattet ist";
                        } + ")"));
    }

    private static String receipt(WithdrawalReceivedEvent e, String when) {
        // All items of one brand have the same status, so one address per brand is right.
        String brands = e.lines().stream()
                .collect(Collectors.groupingBy(Line::brandName, LinkedHashMap::new, Collectors.toList()))
                .entrySet().stream().map(b -> {
                    String address = b.getValue().get(0).returnAddress();
                    return b.getKey() + "\n" + list(b.getValue(), Line::description) + "\n" + (address == null
                            ? "Noch nicht versendet, wir fragen bei der Marke nach." : "Rücksendeadresse:\n" + address);
                }).collect(Collectors.joining("\n\n"));
        return "Wir haben deinen Widerruf zu Bestellung " + e.orderNumber() + " am " + when + " erhalten.\n\n"
                + (e.customerName() == null ? "" : "Name: " + e.customerName() + "\n")
                + "E-Mail: " + e.customerEmail() + "\n\nBetroffene Artikel:\n\n" + brands
                + (StringUtils.hasText(e.note()) ? "\n\nDeine Anmerkung:\n" + e.note() : "");
    }

    private static String list(List<Line> lines, Function<Line, String> f) {
        return lines.stream().map(l -> "- " + f.apply(l)).collect(Collectors.joining("\n"));
    }

    private void send(String type, String order, String to, String subject, String body) {
        send(type, order, to, () -> emailService.sendPlainTextEmail(to, subject, body));
    }

    private void send(String type, String order, String to, Runnable mail) {
        if (to == null) {
            log.error("EMAIL_DELIVERY_FAILURE type={} order={} reason=no recipient address", type, order);
            return;
        }
        try {
            mail.run();
        } catch (Exception ex) {
            log.error("EMAIL_DELIVERY_FAILURE type={} order={} reason={}", type, order, ex.getMessage());
        }
    }
}
