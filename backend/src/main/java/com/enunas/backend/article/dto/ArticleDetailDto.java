package com.enunas.backend.article.dto;

import java.time.LocalDateTime;
import java.util.List;

/** Public article page. Everything an SSR page needs for Article/FAQPage/BreadcrumbList markup. */
public record ArticleDetailDto(
        String slug, String title, String summary, String bodyMarkdown, String coverUrl, String coverAlt,
        String metaTitle, String metaDescription, String authorName,
        LocalDateTime publishedAt, LocalDateTime updatedAt,
        List<FaqDto> faqs, List<BrandLinkDto> brands, List<Long> productIds) {

    public record BrandLinkDto(String name, String slug, String logoUrl, String websiteUrl,
                               String instagramHandle, String tiktokHandle) {}
}
