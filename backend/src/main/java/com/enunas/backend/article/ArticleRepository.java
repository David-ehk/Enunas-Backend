package com.enunas.backend.article;

import com.enunas.backend.article.dto.ArticleSitemapEntryDto;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ArticleRepository extends JpaRepository<Article, Long> {

    boolean existsBySlug(String slug);

    boolean existsBySlugAndIdNot(String slug, Long id);

    Optional<Article> findBySlugAndStatus(String slug, ArticleStatus status);

    @Query("SELECT new com.enunas.backend.article.dto.ArticleSitemapEntryDto(a.slug, a.updatedAt) FROM Article a "
           + "WHERE a.status = com.enunas.backend.article.ArticleStatus.PUBLISHED "
           + "ORDER BY a.publishedAt DESC, a.id DESC")
    List<ArticleSitemapEntryDto> findSitemapEntries();

    @Query("SELECT a FROM Article a WHERE a.status = com.enunas.backend.article.ArticleStatus.PUBLISHED "
           + "ORDER BY a.publishedAt DESC, a.id DESC")
    Page<Article> findPublished(Pageable pageable);

    @Query("SELECT a FROM Article a WHERE a.status = com.enunas.backend.article.ArticleStatus.PUBLISHED "
           + "AND :brandId MEMBER OF a.brandIds ORDER BY a.publishedAt DESC, a.id DESC")
    Page<Article> findPublishedByBrand(@Param("brandId") Long brandId, Pageable pageable);
}
