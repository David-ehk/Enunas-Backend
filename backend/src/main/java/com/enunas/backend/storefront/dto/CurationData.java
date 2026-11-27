package com.enunas.backend.storefront.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/** The curated lists as product ids (strings), in display order. */
public record CurationData(List<String> trendy, List<String> drops, Map<String, List<String>> recommendations,
                           List<String> cartUpsell) {

    /** Strict on purpose: a mistyped top-level key must 400, not silently empty a list. */
    @JsonCreator
    static CurationData fromJson(@JsonProperty("trendy") List<String> trendy,
                                 @JsonProperty("drops") List<String> drops,
                                 @JsonProperty("recommendations") Map<String, List<String>> recommendations,
                                 @JsonProperty("cartUpsell") List<String> cartUpsell,
                                 @JsonAnySetter Map<String, Object> unknown) {
        if (unknown != null && !unknown.isEmpty()) {
            throw new IllegalArgumentException("Unknown curation keys: " + unknown.keySet());
        }
        return new CurationData(trendy, drops, recommendations, cartUpsell);
    }
}
