package com.enunas.backend.business.excluded;

import com.enunas.backend.order.Order;
import com.enunas.backend.order.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ExcludedOrderService {

    private final ExcludedOrderRepository repository;
    private final OrderRepository orderRepository;
    private final JdbcTemplate jdbc;

    @Transactional
    public ExcludedOrderDto exclude(Long orderId, String reason, String adminEmail) {
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new IllegalArgumentException("Reason is required (max 500 characters)");
        }
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderId));
        if (repository.existsById(orderId)) {
            throw new IllegalStateException("Order is already excluded: " + orderId);
        }
        ExcludedOrder e = new ExcludedOrder();
        e.setOrderId(orderId);
        e.setReason(reason.trim());
        e.setExcludedBy(adminEmail);
        e.setExcludedAt(LocalDateTime.now());
        repository.save(e);
        log(orderId, "EXCLUDE", e.getReason(), adminEmail);
        return toDto(e, order.getOrderNumber());
    }

    @Transactional
    public void restore(Long orderId, String adminEmail) {
        ExcludedOrder e = repository.findById(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Order is not excluded: " + orderId));
        repository.delete(e);
        log(orderId, "RESTORE", null, adminEmail);
    }

    @Transactional(readOnly = true)
    public List<ExcludedOrderDto> list() {
        return repository.findAll().stream()
                .map(e -> toDto(e, orderRepository.findById(e.getOrderId()).map(Order::getOrderNumber).orElse(null)))
                .toList();
    }

    private void log(Long orderId, String action, String reason, String adminEmail) {
        jdbc.update("INSERT INTO excluded_order_log (order_id, action, reason, admin_email, at) VALUES (?,?,?,?,?)",
                orderId, action, reason, adminEmail, LocalDateTime.now());
    }

    private static ExcludedOrderDto toDto(ExcludedOrder e, String orderNumber) {
        return new ExcludedOrderDto(e.getOrderId(), orderNumber, e.getReason(), e.getExcludedBy(), e.getExcludedAt());
    }
}
