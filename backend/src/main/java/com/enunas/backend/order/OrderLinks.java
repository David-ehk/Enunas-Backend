package com.enunas.backend.order;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class OrderLinks {

    @Value("${app.frontend.base-url}")
    private String frontendBaseUrl;

    /** Where Mollie returns the customer after paying. The mails link to the order in /account instead. */
    String confirmationPage(Order order) {
        return frontendBaseUrl + "/orders/" + order.getOrderNumber() + "/confirmation";
    }
}
