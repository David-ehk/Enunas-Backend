package com.enunas.backend.order;

/** A brand reported that it has a problem shipping its items; {@code description} is its own text. */
public record ShippingProblemReportedEvent(String orderNumber, String brandName, String description) {}
