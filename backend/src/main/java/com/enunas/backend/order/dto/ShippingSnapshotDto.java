package com.enunas.backend.order.dto;

import com.enunas.backend.order.Order;
import com.enunas.backend.order.OrderItem;
import com.enunas.backend.order.OrderShippingSnapshot;
import com.enunas.backend.shipping.ShippingCalculationMethod;
import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Getter
@Builder
public class ShippingSnapshotDto {

    private Long brandId;
    private String brandName;
    private BigDecimal amount;
    private String currency;
    private ShippingCalculationMethod calculationMethod;

    public static ShippingSnapshotDto from(OrderShippingSnapshot snapshot, String brandName) {
        return ShippingSnapshotDto.builder()
                .brandId(snapshot.getBrandPartnerId())
                .brandName(brandName)
                .amount(snapshot.getAmount())
                .currency(snapshot.getCurrency())
                .calculationMethod(snapshot.getCalculationMethod())
                .build();
    }

    public static List<ShippingSnapshotDto> listFrom(Order order, List<OrderShippingSnapshot> snapshots) {
        Map<Long, String> brandNames = new HashMap<>();
        for (OrderItem item : order.getItems()) {
            if (item.getBrandId() != null) brandNames.putIfAbsent(item.getBrandId(), item.getBrandSnapshotName());
        }
        return snapshots.stream()
                .map(s -> ShippingSnapshotDto.from(s, brandNames.get(s.getBrandPartnerId())))
                .toList();
    }
}
