package com.enunas.backend.payment.alert;

import com.enunas.backend.order.Order;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class PaymentAlertDtoTest {

    /** The website shows the text and the unclear note only for ITEM_REFUND_FAILED. */
    @ParameterizedTest
    @EnumSource(names = {"ITEM_REFUND_FAILED", "ORDER_REFUND_FAILED", "REFUND_UNCLEAR"})
    void refundAlerts_keepTheTypeTheWebsiteKnows(PaymentAlert.Type type) {
        PaymentAlertDto dto = PaymentAlertDto.from(
                PaymentAlert.builder().order(mock(Order.class)).type(type).bookingNote("Ergebnis unklar").build());

        assertThat(dto.type()).isEqualTo(PaymentAlert.Type.ITEM_REFUND_FAILED);
        assertThat(dto.bookingNote()).isEqualTo("Ergebnis unklar");
    }

    @ParameterizedTest
    @EnumSource(names = {"CHARGEBACK", "EXTERNAL_REFUND"})
    void otherAlerts_keepTheirType(PaymentAlert.Type type) {
        assertThat(PaymentAlertDto.from(PaymentAlert.builder().order(mock(Order.class)).type(type).build()).type())
                .isEqualTo(type);
    }
}
