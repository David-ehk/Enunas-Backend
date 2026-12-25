package com.enunas.backend.discount.integration;

import com.enunas.backend.user.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** A brand's code works only while Enunas has approved the offer that is on sale. */
@SuppressWarnings("rawtypes")
class DiscountApprovalIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final String BLOCKED_TEXT = "Dieser Code wurde von Enunas gesperrt. Du kannst ihn nicht ändern.";

    @Autowired private TransactionTemplate tx;

    private String brand;
    private String customer;
    private long listing;

    @BeforeEach
    void seed() {
        BrandFixture acme = seedBrand("Acme", "acme", "0.3000");
        seedCustomer();
        listing = seedListing(acme.brand(), acme.user(), "100.00", 50);
        brand = login("acme@it.local", "Brand123!");
        customer = login("customer@it.local", "Customer123!");
    }

    // ===== checkout =====

    @Test
    void newBrandCode_waits_andDoesNotWork() {
        ResponseEntity<Map> created = createWaitingBrandDiscount(brand, Map.of("code", "ACME10", "percent", 0.10));

        assertThat(created.getStatusCode().value()).isEqualTo(201);
        assertThat(created.getBody().get("approvalStatus")).isEqualTo("WAITING");
        assertThat(created.getBody().get("active")).isEqualTo(true);
        assertRefused(order("ACME10"), "Discount code is not active");
        assertRefused(preview("ACME10"), "Discount code is not active");
        assertThat(usedCount("ACME10")).isZero();
    }

    @Test
    void newAdminCode_worksAtOnce() {
        ResponseEntity<Map> created = createAdminDiscount(admin(), Map.of("code", "WELCOME10", "percent", 0.10));

        assertThat(created.getBody().get("approvalStatus")).isEqualTo("APPROVED");
        assertThat(order("WELCOME10").getStatusCode().value()).isEqualTo(201);
    }

    @Test
    void approvedAndOn_works_offDoesNot() {
        long id = code("APPROVED", null);
        assertThat(order("ACME10").getStatusCode().value()).isEqualTo(201);

        jdbc.update("UPDATE discount_codes SET active = false WHERE id = ?", id);
        assertRefused(order("ACME10"), "Discount code is not active");

        jdbc.update("UPDATE discount_codes SET active = true, approval_status = 'WAITING' WHERE id = ?", id);
        assertRefused(order("ACME10"), "Discount code is not active");
    }

    @Test
    void reserveUsage_needsBoth() {
        long id = code("APPROVED", null);
        assertThat(reserve(id)).isEqualTo(1);

        jdbc.update("UPDATE discount_codes SET approval_status = 'BLOCKED' WHERE id = ?", id);
        assertThat(reserve(id)).isZero();

        jdbc.update("UPDATE discount_codes SET approval_status = 'APPROVED', active = false WHERE id = ?", id);
        assertThat(reserve(id)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"REJECTED", "BLOCKED"})
    void refusedCode_worksNeitherInThePreviewNorInAnOrder(String approval) {
        code(approval, null);

        assertRefused(preview("ACME10"), "Discount code is not active");
        assertRefused(order("ACME10"), "Discount code is not active");
        assertThat(usedCount("ACME10")).isZero();
    }

    /** The brand may raise the offer, or the admin reject it, between the check of the code and the use. */
    @ParameterizedTest
    @ValueSource(strings = {"WAITING", "REJECTED"})
    void reserveUsage_refusesACodeThatIsNotApproved(String approval) {
        long id = code(approval, null);

        assertThat(reserve(id)).isZero();
        assertThat(usedCount("ACME10")).isZero();
    }

    // ===== a change by the brand =====

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"percent\":0.11}",
            "{\"validFrom\":\"2027-01-09T00:00:00\"}",
            "{\"validUntil\":\"2027-01-21T00:00:00\"}",
            "{\"maxUses\":11}"})
    void biggerOffer_waitsAgain(String change) {
        long id = limitedApprovedCode();

        assertThat(updated(id, change).get("approvalStatus")).isEqualTo("WAITING");
        assertThat(row(id).get("approval_status")).isEqualTo("WAITING");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"percent\":0.09}",
            "{\"validFrom\":\"2027-01-11T00:00:00\"}",
            "{\"validUntil\":\"2027-01-19T00:00:00\"}",
            "{\"maxUses\":9}",
            "{\"active\":false}",
            "{\"active\":true}",
            "{\"percent\":0.1,\"validFrom\":\"2027-01-10T00:00:00\",\"validUntil\":\"2027-01-20T00:00:00\",\"maxUses\":10,\"active\":true}"})
    void smallerOffer_staysApproved(String change) {
        long id = limitedApprovedCode();

        assertThat(updated(id, change).get("approvalStatus")).isEqualTo("APPROVED");
        assertThat(row(id).get("approval_status")).isEqualTo("APPROVED");
    }

    @Test
    void limitOnAnUnlimitedCode_staysApproved() {
        long id = code("APPROVED", null);

        Map answer = updated(id,
                "{\"validFrom\":\"2027-01-10T00:00:00\",\"validUntil\":\"2027-01-20T00:00:00\",\"maxUses\":10}");

        assertThat(answer.get("approvalStatus")).isEqualTo("APPROVED");
        assertThat(answer.get("maxUses")).isEqualTo(10);
    }

    @Test
    void rejectedCode_changedTerms_waitsAgain() {
        long id = code("REJECTED", "Zu viel");

        Map answer = updated(id, "{\"percent\":0.05}");

        assertThat(answer.get("approvalStatus")).isEqualTo("WAITING");
        assertThat(answer.get("rejectionReason")).isNull();
        assertThat(row(id).get("rejection_reason")).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"validFrom\":\"2027-01-11T00:00:00\"}",
            "{\"validUntil\":\"2027-01-19T00:00:00\"}",
            "{\"maxUses\":9}"})
    void rejectedCode_changedLimit_waitsAgain(String change) {
        long id = limitedCode("REJECTED", "Zu lang");

        Map answer = updated(id, change);

        assertThat(answer.get("approvalStatus")).isEqualTo("WAITING");
        assertThat(answer.get("rejectionReason")).isNull();
    }

    @Test
    void rejectedCode_firstLimit_waitsAgain() {
        long id = code("REJECTED", "Zu oft");

        assertThat(updated(id, "{\"maxUses\":10}").get("approvalStatus")).isEqualTo("WAITING");
    }

    @Test
    void rejectedCode_savedUnchanged_staysRejected() {
        long id = limitedCode("REJECTED", "Zu viel");

        Map answer = updated(id, "{\"percent\":0.1,\"validFrom\":\"2027-01-10T00:00:00\","
                + "\"validUntil\":\"2027-01-20T00:00:00\",\"maxUses\":10,\"active\":true}");

        assertThat(answer.get("approvalStatus")).isEqualTo("REJECTED");
        assertThat(answer.get("rejectionReason")).isEqualTo("Zu viel");
    }

    /** The column keeps 4 decimals: more of them would count as a change and be stored as none. */
    @Test
    void percentWithMoreThanFourDecimals_isRefused() {
        long id = code("REJECTED", "Zu viel");
        Map<String, Object> before = row(id);

        assertThat(update(id, "{\"percent\":0.10004}").getStatusCode().value()).isEqualTo(400);

        assertThat(row(id)).isEqualTo(before);
        assertThat(update(id, "{\"percent\":0.0999}").getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void rejectedCode_onlySwitched_staysRejected() {
        long id = code("REJECTED", "Zu viel");

        Map answer = updated(id, "{\"active\":false}");

        assertThat(answer.get("approvalStatus")).isEqualTo("REJECTED");
        assertThat(answer.get("rejectionReason")).isEqualTo("Zu viel");
        assertThat(row(id).get("rejection_reason")).isEqualTo("Zu viel");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"active\":true}", "{\"active\":false}", "{\"percent\":0.05}"})
    void blockedCode_brandCanChangeNothing(String change) {
        long id = code("BLOCKED", null);
        Map<String, Object> before = row(id);

        assertRefused(update(id, change), BLOCKED_TEXT);

        assertThat(row(id)).isEqualTo(before);
    }

    @Test
    void aChangeAnswersWithTheNewVersion_aCustomersUseKeepsIt() {
        long id = code("APPROVED", null);
        long before = version(id);

        long answered = ((Number) updated(id, "{\"percent\":0.05}").get("version")).longValue();
        assertThat(answered).isGreaterThan(before).isEqualTo(version(id));

        assertThat(order("ACME10").getStatusCode().value()).isEqualTo(201);
        assertThat(version(id)).isEqualTo(answered);
    }

    @Test
    void anAdminsChangeAnswersWithTheNewVersion() {
        String admin = admin();
        long id = ((Number) createAdminDiscount(admin, Map.of("code", "WELCOME10", "percent", 0.10))
                .getBody().get("id")).longValue();
        long before = version(id);

        ResponseEntity<Map> resp = put("/admin/discounts/" + id, admin, "{\"percent\":0.05}");

        assertThat(((Number) resp.getBody().get("version")).longValue()).isGreaterThan(before).isEqualTo(version(id));
        assertThat(resp.getBody().get("approvalStatus")).isEqualTo("APPROVED");
    }

    // ===== two at once =====

    @ParameterizedTest
    @CsvSource({"/brand/discounts/, BRAND", "/admin/discounts/, ADMIN"})
    void updateDuringACheckout_losesNoUse(String path, String type) throws Exception {
        String token = type.equals("BRAND") ? brand : admin();
        Map<String, Object> body = Map.of("code", "RACE10", "percent", 0.10);
        long id = ((Number) (type.equals("BRAND") ? createBrandDiscount(token, body) : createAdminDiscount(token, body))
                .getBody().get("id")).longValue();

        ResponseEntity<Map> resp = requestDuringUpdate(
                "UPDATE discount_codes SET used_count = used_count + 1 WHERE id = ?", id,
                () -> put(path + id, token, "{\"active\":false}"));

        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(200);
        assertThat(row(id).get("active")).isEqualTo(false);
        assertThat(usedCount("RACE10")).isEqualTo(1);
    }

    @Test
    void blockDuringACheckout_refusesTheOrder() throws Exception {
        long id = code("APPROVED", null);

        ResponseEntity<Map> resp = requestDuringUpdate(
                "UPDATE discount_codes SET approval_status = 'BLOCKED' WHERE id = ?", id, () -> order("ACME10"));

        assertRefused(resp, "Discount code is no longer available");
        assertThat(usedCount("ACME10")).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Long.class)).isZero();
    }

    // ===== helpers =====

    private String admin() {
        seedUser("admin@it.local", "Admin123!", Role.ADMIN);
        return login("admin@it.local", "Admin123!");
    }

    /** ACME10 with 10 percent and no limits. The decision itself comes from the admin, so it is set by hand here. */
    private long code(String approval, String reason) {
        return code(Map.of("code", "ACME10", "percent", 0.10), approval, reason);
    }

    private long limitedApprovedCode() {
        return limitedCode("APPROVED", null);
    }

    private long limitedCode(String approval, String reason) {
        return code(Map.of("code", "ACME10", "percent", 0.10, "validFrom", "2027-01-10T00:00:00",
                "validUntil", "2027-01-20T00:00:00", "maxUses", 10), approval, reason);
    }

    private long code(Map<String, Object> body, String approval, String reason) {
        ResponseEntity<Map> created = createWaitingBrandDiscount(brand, body);
        assertThat(created.getStatusCode().value()).as("%s", created.getBody()).isEqualTo(201);
        long id = ((Number) created.getBody().get("id")).longValue();
        jdbc.update("UPDATE discount_codes SET approval_status = ?, rejection_reason = ? WHERE id = ?",
                approval, reason, id);
        return id;
    }

    private ResponseEntity<Map> order(String code) {
        return postOrder(customer, code, List.of(item(listing, 1)));
    }

    private ResponseEntity<Map> preview(String code) {
        Map<String, Object> body = new HashMap<>();
        body.put("items", List.of(item(listing, 1)));
        body.put("shippingAddress", Map.of("firstName", "John", "lastName", "Doe", "street", "Hauptstrasse",
                "houseNumber", "1", "city", "Berlin", "postalCode", "10115", "country", "DE"));
        body.put("discountCode", code);
        return rest.exchange("/orders/preview", HttpMethod.POST, new HttpEntity<>(body, auth(customer)), Map.class);
    }

    private ResponseEntity<Map> put(String path, String token, String json) {
        Map<?, ?> body = JsonMapper.shared().readValue(json, Map.class);
        return rest.exchange(path, HttpMethod.PUT, new HttpEntity<>(body, auth(token)), Map.class);
    }

    private ResponseEntity<Map> update(long id, String json) {
        return put("/brand/discounts/" + id, brand, json);
    }

    private Map updated(long id, String json) {
        ResponseEntity<Map> resp = update(id, json);
        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(200);
        return resp.getBody();
    }

    private void assertRefused(ResponseEntity<Map> resp, String message) {
        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(409);
        assertThat(resp.getBody().get("message")).isEqualTo(message);
    }

    private int reserve(long id) {
        return tx.execute(s -> discountCodeRepository.reserveUsage(id));
    }

    private Map<String, Object> row(long id) {
        return jdbc.queryForMap("SELECT * FROM discount_codes WHERE id = ?", id);
    }

    private long version(long id) {
        return ((Number) row(id).get("version")).longValue();
    }
}
