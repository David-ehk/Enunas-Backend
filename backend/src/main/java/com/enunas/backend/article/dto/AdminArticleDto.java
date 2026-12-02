package com.enunas.backend.article.dto;

import com.enunas.backend.article.Article;
import com.enunas.backend.media.storage.MediaUrlResolver;

import java.time.LocalDateTime;
import java.util.List;

public record AdminArticleDto(
        Long id, String slug, String title, String summary, String bodyMarkdown,
        String coverStorageKey, String coverUrl, String coverAlt,
        String metaTitle, String metaDescription, String authorName, String status,
        LocalDateTime firstPublishedAt, LocalDateTime publishedAt,
        LocalDateTime updatedAt, LocalDateTime createdAt,
        List<FaqDto> faqs, List<Long> brandIds, List<Long> productIds) {

    public static AdminArticleDto from(Article a, MediaUrlResolver urls) {
        return new AdminArticleDto(a.getId(), a.getSlug(), a.getTitle(), a.getSummary(), a.getBodyMarkdown(),
                a.getCoverStorageKey(), urls.resolve(a.getCoverStorageKey()), a.getCoverAlt(),
                a.getMetaTitle(), a.getMetaDescription(), a.getAuthorName(), a.getStatus().name(),
                a.getFirstPublishedAt(), a.getPublishedAt(), a.getUpdatedAt(), a.getCreatedAt(),
                a.getFaqs().stream().map(f -> new FaqDto(f.getQuestion(), f.getAnswer())).toList(),
                a.brandIdsInOrder(), a.productIdsInOrder());
    }
}
