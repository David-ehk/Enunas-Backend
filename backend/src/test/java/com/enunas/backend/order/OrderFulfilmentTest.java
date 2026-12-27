package com.enunas.backend.order;

import com.enunas.backend.product.productvariant.ProductVariant;
import com.enunas.backend.brandpartner.BrandPartner;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class OrderFulfilmentTest {

    private final OrderItem kept = item(1L, 10L);
    private final OrderItem withdrawn = item(2L, 10L);
    private final OrderItem otherBrand = item(3L, 20L);
    private final OrderItem answered = item(4L, 10L);
    private final Order order = Order.builder().id(1L).items(List.of(kept, withdrawn, otherBrand, answered)).build();

    OrderFulfilmentTest() {
        answered.setNotShippedConfirmedAt(LocalDateTime.now());   // withdrawn, "Nicht versendet"
    }

    @Test
    void openWithdrawn_waitsForTheBrandUntilItsParcelLeft() {
        assertThat(fulfilment().openWithdrawn(10L)).containsExactly(withdrawn);
        assertThat(fulfilment().openWithdrawn(20L)).isEmpty();
        assertThat(fulfilment(shipment(10L, ShipmentStatus.PROBLEM)).openWithdrawn(10L)).containsExactly(withdrawn);
        assertThat(fulfilment(shipment(10L, ShipmentStatus.SHIPPED)).openWithdrawn(10L)).isEmpty();
    }

    @Test
    void leftToShip_untilEveryBrandWithAKeptItemShipped() {
        assertThat(fulfilment().notWithdrawn()).containsExactly(kept, otherBrand);
        assertThat(fulfilment(shipment(10L, ShipmentStatus.SHIPPED)).leftToShip()).isTrue();
        assertThat(fulfilment(shipment(10L, ShipmentStatus.SHIPPED), shipment(20L, ShipmentStatus.SHIPPED))
                .leftToShip()).isFalse();
    }

    @Test
    void withdrawnNotReturned_skipsFullyReturnedItems() {
        assertThat(fulfilment().withdrawnNotReturned(Map.of(2L, 1))).containsExactly(withdrawn);
        assertThat(fulfilment().withdrawnNotReturned(Map.of(2L, 2))).isEmpty();
    }

    private OrderFulfilment fulfilment(OrderShipment... shipments) {
        return OrderFulfilment.of(order, Set.of(2L, 4L), List.of(shipments));
    }

    private static OrderItem item(Long id, Long brandId) {
        ProductVariant variant = mock(ProductVariant.class, RETURNS_DEEP_STUBS);
        when(variant.getProduct().getBrand().getId()).thenReturn(brandId);
        return OrderItem.builder().id(id).variant(variant).quantity(2).build();
    }

    private static OrderShipment shipment(Long brandId, ShipmentStatus status) {
        BrandPartner brand = new BrandPartner();
        brand.setId(brandId);
        OrderShipment shipment = OrderShipment.awaiting(null, brand);
        shipment.setStatus(status);
        return shipment;
    }
}
