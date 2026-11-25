package com.enunas.backend.storefront;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.recommendations")
public record RecommendationProperties(double halfLifeDays, double lastPurchaseBonus) {
}
