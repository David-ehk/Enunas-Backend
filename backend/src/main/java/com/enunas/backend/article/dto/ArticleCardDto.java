package com.enunas.backend.article.dto;

import java.time.LocalDateTime;
import java.util.List;

/** One row of the public article list. Brands are already filtered to ACTIVE ones. */
public record ArticleCardDto(
        String slug, String title, String summary, String coverUrl, String coverAlt,
        LocalDateTime publishedAt, LocalDateTime updatedAt, List<BrandRef> brands) {

    public record BrandRef(String name, String slug) {}
}
