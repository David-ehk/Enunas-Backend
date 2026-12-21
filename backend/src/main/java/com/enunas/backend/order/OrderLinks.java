package com.enunas.backend.order;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class OrderLinks {

    @Value("${app.frontend.base-url}")
    private String frontendBaseUrl;

    /** The order-detail page the customer is sent to from every mail about this order. */
    String confirmationPage(Order order) {
        return frontendBaseUrl + "/orders/" + order.getOrderNumber() + "/confirmation";
    }
}
