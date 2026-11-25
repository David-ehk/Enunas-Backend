package com.enunas.backend.storefront;

import com.enunas.backend.product.ProductCatalogueCategory;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

public enum Segment {
    STREETWEAR, CULTURAL, ATHLEISURE, EXPERIMENTAL, STAR;

    /** Tie-break order, STAR first. */
    public static final List<Segment> PRIORITY = List.of(STAR, STREETWEAR, CULTURAL, ATHLEISURE, EXPERIMENTAL);
    /** Segments a customer can score in (STAR is a catalogue flag, not a taste). */
    public static final List<Segment> SCORED = List.of(STREETWEAR, CULTURAL, ATHLEISURE, EXPERIMENTAL);

    @JsonValue
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<Segment> fromKey(String key) {
        return Arrays.stream(values()).filter(s -> s.key().equals(key)).findFirst();
    }

    /** Empty for a catalogue category with no segment yet: it simply doesn't count toward recommendations. */
    public static Optional<Segment> of(ProductCatalogueCategory category) {
        return Arrays.stream(values()).filter(s -> s.name().equals(category.name())).findFirst();
    }
}
