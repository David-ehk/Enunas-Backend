package com.enunas.backend.order.integration;

import com.enunas.backend.customer.Customer;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.order.FounderNoteRepository;
import com.enunas.backend.order.FounderNoteService;
import com.enunas.backend.order.OrderShipmentRepository;
import com.enunas.backend.order.OrderStatus;
import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.Role;
import com.enunas.backend.user.User;
import com.enunas.backend.withdrawal.WithdrawalDeclarationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** The founder's thank-you: at most once per customer, only while what it says is true. */
@ExtendWith(OutputCaptureExtension.class)
class FounderNoteIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    @Autowired private FounderNoteRepository noteRepository;
    @Autowired private OrderShipmentRepository shipmentRepository;
    @Autowired private WithdrawalDeclarationRepository withdrawalRepository;
    @Autowired private TransactionTemplate transactionTemplate;

    private final EmailService mail = mock(EmailService.class);

    private User admin;
    private String token;
    private BrandFixture alpha, beta;
    private long alphaListing, betaListing;

    @BeforeEach
    void seed() {
        admin = seedAdmin();
        seedCustomer();
        token = login("customer@it.local", "Customer123!");
        alpha = seedBrand("Alpha", "alpha", "0.20");
        beta = seedBrand("Beta", "beta", "0.20");
        alphaListing = seedListing(alpha.brand(), alpha.user(), "29.95", 20);
        betaListing = seedListing(beta.brand(), beta.user(), "29.95", 20);
    }

    private long order(long... listings) {
        var items = Arrays.stream(listings).mapToObj(l -> item(l, 1)).toList();
        var response = postOrder(token, null, items);
        assertThat(response.getStatusCode().is2xxSuccessful()).as("create order: %s", response.getBody()).isTrue();
        return orderId(response);
    }

    private long paidOrder(long... listings) {
        long id = order(listings);
        confirmPaid(id);
        return id;
    }

    /** The sender as it would run at {@code time} Berlin time, {@code daysAhead} days from today. */
    private FounderNoteService senderAt(int daysAhead, String time) {
        return senderAt(daysAhead, time, noteRepository);
    }

    private FounderNoteService senderAt(int daysAhead, String time, FounderNoteRepository notes) {
        var instant = ZonedDateTime.of(LocalDate.now(BERLIN).plusDays(daysAhead), LocalTime.parse(time), BERLIN)
                .toInstant();
        return new FounderNoteService(notes, orderRepository, shipmentRepository, withdrawalRepository, mail,
                Clock.fixed(instant, ZoneOffset.UTC), transactionTemplate, "https://enunas.com");
    }

    /** Two days ahead at noon: past the one-day delay, inside the give-up window. */
    private void runWhenDue() {
        senderAt(2, "12:00").sendDueNotes();
    }

    private List<String> sentTexts(int expected) {
        var text = ArgumentCaptor.forClass(String.class);
        verify(mail, times(expected)).sendPlainTextEmail(anyString(), anyString(), text.capture());
        return text.getAllValues();
    }

    private List<Map<String, Object>> notes() {
        return jdbc.queryForList("SELECT * FROM founder_notes");
    }

    private LocalDateTime dueAt() {
        return ((Timestamp) notes().get(0).get("due_at")).toLocalDateTime();
    }

    private void setStatus(long orderId, OrderStatus status) {
        jdbc.update("UPDATE orders SET status = ? WHERE id = ?", status.name(), orderId);
    }

    private void shipmentRow(long orderId, BrandFixture brand, String status) {
        jdbc.update("INSERT INTO order_shipments (order_id, brand_partner_id, status, shipped_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, CASE WHEN ? = 'SHIPPED' THEN now() END, now(), now())",
                orderId, brand.brand().getId(), status, status);
    }

    // ── scheduling ──

    @Test
    void onlyTheFirstPaidOrderSchedulesANote() {
        paidOrder(alphaListing);
        LocalDateTime firstDue = dueAt();
        paidOrder(betaListing);

        assertThat(notes()).hasSize(1);
        assertThat(dueAt()).isEqualTo(firstDue);
    }

    @Test
    void noteIsDueTheNextDayAtAnUnevenAfternoonTime() {
        paidOrder(alphaListing);

        var due = dueAt().atZone(ZoneOffset.UTC).withZoneSameInstant(BERLIN);
        assertThat(due.toLocalDate()).isEqualTo(LocalDate.now(BERLIN).plusDays(1));
        assertThat(due.toLocalTime()).isBetween(LocalTime.of(11, 0), LocalTime.of(17, 59));
        assertThat(due.getMinute() % 5).isNotZero();
    }

    @Test
    void sentAtItsOwnMinute_notAMinuteEarlier() {
        paidOrder(alphaListing);
        var due = dueAt().atZone(ZoneOffset.UTC).withZoneSameInstant(BERLIN);
        int daysAhead = (int) java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(BERLIN), due.toLocalDate());

        senderAt(daysAhead, due.toLocalTime().minusMinutes(1).toString()).sendDueNotes();
        verifyNoInteractions(mail);

        senderAt(daysAhead, due.toLocalTime().toString()).sendDueNotes();
        sentTexts(1);
    }

    @Test
    void unpaidOrderSchedulesNothing() {
        order(alphaListing);
        assertThat(notes()).isEmpty();
    }

    @Test
    void adminConfirmedPaymentSchedulesANoteToo() {
        long id = order(alphaListing);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(admin, null, admin.getAuthorities()));
        try {
            orderService.updateOrderStatus(id, OrderStatus.PAID);
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertThat(notes()).hasSize(1);
    }

    @Test
    void firstOrderCancelledBeforeTheNoteWentOut_nextPaidOrderGetsIt() {
        long cancelled = paidOrder(alphaListing);
        setStatus(cancelled, OrderStatus.CANCELLED);
        jdbc.update("UPDATE founder_notes SET due_at = now() - interval '10 days',"
                + " expires_at = now() - interval '7 days'"); // long expired

        paidOrder(betaListing);

        assertThat(notes()).hasSize(1);
        runWhenDue();
        assertThat(sentTexts(1).get(0)).contains("Beta kümmert sich");
    }

    @Test
    void secondOrderPaidBeforeTheFirstWasCancelled_stillGetsTheNote() {
        long first = paidOrder(alphaListing);
        paidOrder(betaListing);
        setStatus(first, OrderStatus.CANCELLED);

        runWhenDue();

        assertThat(sentTexts(1).get(0)).contains("Beta kümmert sich").doesNotContain("Alpha");
    }

    @Test
    void firstOrderCancelledAfterTheNoteWentOut_noSecondNote() {
        long first = paidOrder(alphaListing);
        runWhenDue();
        setStatus(first, OrderStatus.CANCELLED);

        paidOrder(betaListing);
        runWhenDue();

        sentTexts(1);
    }

    // ── sending ──

    @Test
    void brandThatConfirmedItsItemsAsNotShipped_isNotNamed() {
        long id = paidOrder(alphaListing, betaListing);
        jdbc.update("UPDATE order_items SET not_shipped_confirmed_at = now()"
                + " WHERE order_id = ? AND brand_snapshot_name = 'Alpha'", id);

        runWhenDue();

        assertThat(sentTexts(1).get(0)).contains("Beta kümmert sich").doesNotContain("Alpha");
    }

    @Test
    void sendsOnceToTheBuyer_andNeverAgain() {
        paidOrder(alphaListing, betaListing);

        runWhenDue();
        runWhenDue();

        var to = ArgumentCaptor.forClass(String.class);
        var text = ArgumentCaptor.forClass(String.class);
        verify(mail).sendPlainTextEmail(to.capture(), anyString(), text.capture());
        assertThat(to.getValue()).isEqualTo("customer@it.local");
        assertThat(text.getValue()).startsWith("Hey John,").contains("Alpha und Beta kümmern sich");
        assertThat(notes().get(0).get("sent_at")).isNotNull();
    }

    @Test
    void notSentBeforeItIsDue() {
        paidOrder(alphaListing);
        senderAt(0, "12:00").sendDueNotes();
        verifyNoInteractions(mail);
    }

    @Test
    void onlySentDuringBerlinDaytime() {
        paidOrder(alphaListing);

        senderAt(2, "08:59").sendDueNotes();
        senderAt(2, "20:00").sendDueNotes();
        verifyNoInteractions(mail);

        senderAt(2, "19:59").sendDueNotes();
        sentTexts(1);
    }

    @Test
    void failedSendIsRetriedAnHourLater_notEveryMinute() {
        paidOrder(alphaListing);
        doThrow(new RuntimeException("smtp down")).when(mail).sendPlainTextEmail(any(), any(), any());
        runWhenDue();
        assertThat(notes().get(0).get("sent_at")).isNull();
        assertThat(notes().get(0).get("claimed_at")).isNull();

        reset(mail);
        senderAt(2, "12:59").sendDueNotes();
        verifyNoInteractions(mail);
        senderAt(2, "13:00").sendDueNotes();

        sentTexts(1);
        assertThat(notes().get(0).get("sent_at")).isNotNull();
    }

    @Test
    void retriesDoNotExtendTheGiveUpWindow() {
        paidOrder(alphaListing);
        doThrow(new RuntimeException("smtp down")).when(mail).sendPlainTextEmail(any(), any(), any());
        runWhenDue();

        reset(mail);
        senderAt(5, "12:00").sendDueNotes();

        verifyNoInteractions(mail);
    }

    /** The real repository, except for whatever the test makes fail. */
    private FounderNoteRepository failableNotes() {
        return mock(FounderNoteRepository.class, AdditionalAnswers.delegatesTo(noteRepository));
    }

    @Test
    void sentButStatusNotSaved_isNotLoggedAsAFailedDelivery_norResent(CapturedOutput output) {
        paidOrder(alphaListing);
        FounderNoteRepository broken = failableNotes();
        doThrow(new RuntimeException("db down")).when(broken).markSent(any(), any());

        senderAt(2, "12:00", broken).sendDueNotes();
        runWhenDue();

        sentTexts(1);
        assertThat(output).contains("do not resend").contains("db down")
                .doesNotContain("EMAIL_DELIVERY_FAILURE type=founder-note");
    }

    @Test
    void releaseFailingAfterAFailedSend_keepsTheSendErrorInTheLog(CapturedOutput output) {
        paidOrder(alphaListing);
        doThrow(new RuntimeException("smtp down")).when(mail).sendPlainTextEmail(any(), any(), any());
        FounderNoteRepository broken = failableNotes();
        doThrow(new RuntimeException("db down")).when(broken).release(any(), any());

        senderAt(2, "12:00", broken).sendDueNotes();

        assertThat(output).contains("EMAIL_DELIVERY_FAILURE type=founder-note")
                .contains("smtp down").contains("db down");
    }

    @Test
    void givesUpAfterThreeDaysOverdue() {
        paidOrder(alphaListing);
        senderAt(5, "12:00").sendDueNotes();
        verifyNoInteractions(mail);
    }

    @Test
    void oneFailingMailDoesNotAffectTheOthers_andEachIsCommittedOnItsOwn() {
        paidOrder(alphaListing);
        User second = seedUser("second@it.local", "Customer123!", Role.CUSTOMER);
        customerRepository.save(Customer.builder().user(second).build());
        token = login("second@it.local", "Customer123!");
        paidOrder(betaListing);
        // While the second mail is going out, the first one's "sent" must already be committed
        // (jdbc reads on its own connection, so it only sees committed rows).
        doThrow(new RuntimeException("bad address")).when(mail)
                .sendPlainTextEmail(eq("customer@it.local"), any(), any());
        int[] committedClaims = {-1};
        doAnswer(i -> {
            committedClaims[0] = jdbc.queryForObject(
                    "SELECT count(*) FROM founder_notes WHERE claimed_at IS NOT NULL", Integer.class);
            return null;
        }).when(mail).sendPlainTextEmail(eq("second@it.local"), any(), any());

        runWhenDue();

        assertThat(committedClaims[0]).as("claim is committed before the mail leaves").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM founder_notes WHERE sent_at IS NOT NULL",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void orderChangedWhileTheMailIsSending_stillRecordedAsSent_notResent() {
        long id = paidOrder(alphaListing);
        doAnswer(i -> {
            // e.g. the brand ships: a committed order update with a version bump, mid-send.
            jdbc.update("UPDATE orders SET status = 'SHIPPED', version = version + 1 WHERE id = ?", id);
            return null;
        }).when(mail).sendPlainTextEmail(any(), any(), any());

        runWhenDue();
        setStatus(id, OrderStatus.PAID);
        runWhenDue();

        sentTexts(1);
        assertThat(notes().get(0).get("sent_at")).isNotNull();
    }

    @Test
    void secondRunWhileTheFirstIsStillSending_doesNotSendTwice() {
        paidOrder(alphaListing);
        doAnswer(i -> {
            runWhenDue();
            return null;
        }).when(mail).sendPlainTextEmail(any(), any(), any());

        runWhenDue();

        sentTexts(1);
    }

    // ── only while the text is true ──

    @Test
    void cancelledItemsBrandIsNotNamed() {
        long id = paidOrder(alphaListing, betaListing);
        jdbc.update("UPDATE order_items SET cancelled_at = now(), cancellation_reason = 'OUT_OF_STOCK'"
                + " WHERE order_id = ? AND listing_id_snapshot = ?", id, betaListing);

        runWhenDue();

        assertThat(sentTexts(1).get(0)).contains("Alpha kümmert sich").doesNotContain("Beta");
    }

    /** Nobody has answered or refunded the withdrawal yet, so the items themselves still look shippable. */
    @Test
    void everythingLeftToShipWasWithdrawn_nothingIsSent() {
        long id = paidOrder(alphaListing, betaListing);
        shipmentRow(id, alpha, "SHIPPED");
        setStatus(id, OrderStatus.PARTIALLY_SHIPPED);
        withdraw(id, betaListing);

        runWhenDue();

        verifyNoInteractions(mail);
    }

    @Test
    void brandWhoseItemsWereWithdrawn_isNotNamed() {
        long id = paidOrder(alphaListing, betaListing);
        withdraw(id, alphaListing);

        runWhenDue();

        assertThat(sentTexts(1).get(0)).contains("Beta kümmert sich").doesNotContain("Alpha");
    }

    private void withdraw(long orderId, long listing) {
        var row = jdbc.queryForMap("SELECT o.order_number, i.id FROM orders o JOIN order_items i ON i.order_id = o.id"
                + " WHERE o.id = ? AND i.listing_id_snapshot = ?", orderId, listing);
        assertThat(rest.postForEntity("/public/withdrawals", Map.of("orderNumber", row.get("order_number"),
                "email", "customer@it.local", "itemIds", List.of(row.get("id"))), Map.class)
                .getStatusCode().is2xxSuccessful()).isTrue();
    }

    @Test
    void partiallyShipped_namesOnlyBrandsStillPreparing() {
        long id = paidOrder(alphaListing, betaListing);
        shipmentRow(id, alpha, "SHIPPED");
        setStatus(id, OrderStatus.PARTIALLY_SHIPPED);

        runWhenDue();

        assertThat(sentTexts(1).get(0)).contains("Beta kümmert sich").doesNotContain("Alpha");
    }

    @Test
    void brandWithAShippingProblemIsNotNamed() {
        long id = paidOrder(alphaListing, betaListing);
        shipmentRow(id, alpha, "PROBLEM");

        runWhenDue();

        assertThat(sentTexts(1).get(0)).contains("Beta kümmert sich").doesNotContain("Alpha");
    }

    @Test
    void notSentOnceNothingIsBeingPreparedAnyMore() {
        long id = paidOrder(alphaListing);
        for (OrderStatus status : OrderStatus.values()) {
            if (status == OrderStatus.PAID || status == OrderStatus.PARTIALLY_SHIPPED) continue;
            setStatus(id, status);
            runWhenDue();
        }
        verifyNoInteractions(mail);
    }

    @Test
    void backToPaidAfterAnEscalation_isSentThen() {
        long id = paidOrder(alphaListing);
        setStatus(id, OrderStatus.MANUAL_REVIEW);
        runWhenDue();
        verifyNoInteractions(mail);

        setStatus(id, OrderStatus.PAID);
        runWhenDue();

        sentTexts(1);
    }
}
