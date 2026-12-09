package com.enunas.backend.order;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReturnOrderCustomerShipmentTest {

    private static ReturnOrder returnWith(ReturnReason reason) {
        return ReturnOrder.create("R-1", null, null, null, reason, null);
    }

    @Test
    void faultyReasonStoresPostage() {
        ReturnOrder r = returnWith(ReturnReason.DAMAGED);
        r.recordCustomerShipment("DHL", "0034", new BigDecimal("5.49"));
        assertThat(r.getCustomerCarrier()).isEqualTo("DHL");
        assertThat(r.getCustomerTrackingNumber()).isEqualTo("0034");
        assertThat(r.getCustomerPostageCost()).isEqualByComparingTo("5.49");
        assertThat(r.getCustomerShipmentAt()).isNotNull();
    }

    @Test
    void nonFaultyReasonDropsPostage() {
        ReturnOrder r = returnWith(ReturnReason.NO_LONGER_WANTED);
        r.recordCustomerShipment("DHL", "0034", new BigDecimal("5.49"));
        assertThat(r.getCustomerPostageCost()).isNull();
        assertThat(r.getCustomerCarrier()).isEqualTo("DHL");
        assertThat(r.getCustomerTrackingNumber()).isEqualTo("0034");
    }

    @Test
    void secondCallOverwritesAllThree() {
        ReturnOrder r = returnWith(ReturnReason.DEFECTIVE);
        r.recordCustomerShipment("DHL", "0034", new BigDecimal("5.49"));
        r.recordCustomerShipment("UPS", "X", null);
        assertThat(r.getCustomerPostageCost()).isNull();
        assertThat(r.getCustomerCarrier()).isEqualTo("UPS");
        assertThat(r.getCustomerTrackingNumber()).isEqualTo("X");
    }

    @Test
    void allowedWhileApproved() {
        ReturnOrder r = returnWith(ReturnReason.DAMAGED);
        r.setStatus(ReturnStatus.APPROVED);
        r.recordCustomerShipment("DHL", "0034", null);
    }

    @Test
    void rejectedOnceReceived() {
        ReturnOrder r = returnWith(ReturnReason.DAMAGED);
        r.setStatus(ReturnStatus.RECEIVED);
        assertThatThrownBy(() -> r.recordCustomerShipment("DHL", "0034", null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectedWhileClaimInFlight() {
        ReturnOrder r = returnWith(ReturnReason.DAMAGED);
        r.setStatus(ReturnStatus.APPROVED);
        r.setRefundClaimKey("k");
        r.setRefundState(null);
        assertThatThrownBy(() -> r.recordCustomerShipment("DHL", "0034", null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void isFaulty() {
        Set<ReturnReason> faulty = Set.of(ReturnReason.DAMAGED, ReturnReason.DEFECTIVE,
                ReturnReason.NOT_AS_DESCRIBED);
        for (ReturnReason reason : ReturnReason.values()) {
            assertThat(reason.isFaulty()).isEqualTo(faulty.contains(reason));
        }
    }
}
