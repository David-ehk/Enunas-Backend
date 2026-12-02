package com.enunas.backend.article;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * An admin-written blog article: a brand story (one linked brand) or a general guide (any number).
 * Brand/product links and FAQs are ordered lists; the list order is the display order.
 */
@Entity
@Table(name = "articles")
@Getter
@Setter
@NoArgsConstructor
public class Article {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Setter(AccessLevel.NONE)
    @Column(nullable = false, unique = true, length = 160)
    private String slug;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(nullable = false, length = 500)
    private String summary = "";

    @Column(name = "body_markdown", nullable = false, columnDefinition = "TEXT")
    private String bodyMarkdown = "";

    @Column(name = "cover_storage_key", length = 512)
    private String coverStorageKey;

    @Column(name = "cover_alt", length = 300)
    private String coverAlt;

    @Column(name = "meta_title", length = 70)
    private String metaTitle;

    @Column(name = "meta_description", length = 160)
    private String metaDescription;

    @Column(name = "author_name", nullable = false, length = 120)
    private String authorName = "Enunas Redaktion";

    @Setter(AccessLevel.NONE)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ArticleStatus status = ArticleStatus.DRAFT;

    /** Set once on first publish, never cleared: locks the slug so a published URL never changes. */
    @Setter(AccessLevel.NONE)
    @Column(name = "first_published_at")
    private LocalDateTime firstPublishedAt;

    @Setter(AccessLevel.NONE)
    @Column(name = "published_at")
    private LocalDateTime publishedAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @ElementCollection
    @CollectionTable(name = "article_faqs", joinColumns = @JoinColumn(name = "article_id"))
    @OrderColumn(name = "position")
    private List<ArticleFaq> faqs = new ArrayList<>();

    @ElementCollection
    @CollectionTable(name = "article_brands", joinColumns = @JoinColumn(name = "article_id"))
    @OrderColumn(name = "position")
    @Column(name = "brand_partner_id", nullable = false)
    private List<Long> brandIds = new ArrayList<>();

    @ElementCollection
    @CollectionTable(name = "article_products", joinColumns = @JoinColumn(name = "article_id"))
    @OrderColumn(name = "position")
    @Column(name = "product_id", nullable = false)
    private List<Long> productIds = new ArrayList<>();

    /** A published URL must never change, so the slug is frozen once the article was first published. */
    public void changeSlug(String newSlug) {
        if (firstPublishedAt != null && !newSlug.equals(slug)) {
            throw new IllegalStateException("slug is locked after first publish");
        }
        this.slug = newSlug;
    }

    /** No-op when already published. The first publish also sets {@code firstPublishedAt}, the slug lock. */
    public void publish(LocalDateTime now) {
        if (status == ArticleStatus.PUBLISHED) {
            return;
        }
        List<String> missing = new ArrayList<>();
        if (title.isBlank()) missing.add("title");
        if (summary.isBlank()) missing.add("summary");
        if (bodyMarkdown.isBlank()) missing.add("bodyMarkdown");
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Cannot publish, missing: " + String.join(", ", missing));
        }
        status = ArticleStatus.PUBLISHED;
        publishedAt = now;
        if (firstPublishedAt == null) {
            firstPublishedAt = now;
        }
        updatedAt = now;
    }

    public void unpublish(LocalDateTime now) {
        status = ArticleStatus.DRAFT;
        updatedAt = now;
    }

    /**
     * Linked ids without the {@code null} holes Hibernate leaves in an {@code @OrderColumn} list when
     * the referenced row was deleted (ON DELETE CASCADE removes the row but not its position).
     */
    public List<Long> brandIdsInOrder() {
        return brandIds.stream().filter(Objects::nonNull).toList();
    }

    public List<Long> productIdsInOrder() {
        return productIds.stream().filter(Objects::nonNull).toList();
    }
}
