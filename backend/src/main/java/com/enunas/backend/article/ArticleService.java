package com.enunas.backend.article;

import com.enunas.backend.article.dto.AdminArticleDto;
import com.enunas.backend.article.dto.ArticleMediaPresignDto;
import com.enunas.backend.article.dto.ArticleUpsertDto;
import com.enunas.backend.article.dto.ConfirmedMediaDto;
import com.enunas.backend.brandpartner.BrandPartnerRepository;
import com.enunas.backend.media.dto.PresignUploadResponseDto;
import com.enunas.backend.media.storage.MediaPurpose;
import com.enunas.backend.media.storage.MediaStorageService;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.product.ProductRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Admin-side article management. Public reads live in {@link ArticleQueryService}. */
@Service
@RequiredArgsConstructor
public class ArticleService {

    private static final String DEFAULT_AUTHOR = "Enunas Redaktion";
    /** Slugs that would be shadowed by a literal route under /articles. */
    private static final Set<String> RESERVED_SLUGS = Set.of("sitemap");

    private final ArticleRepository articleRepository;
    private final BrandPartnerRepository brandPartnerRepository;
    private final ProductRepository productRepository;
    private final MediaStorageService mediaStorageService;
    private final MediaUrlResolver mediaUrlResolver;
    private final Clock clock;

    @Transactional
    public AdminArticleDto create(ArticleUpsertDto dto) {
        Article article = new Article();
        article.changeSlug(newSlug(dto));
        article.setCreatedAt(LocalDateTime.now(clock));
        apply(article, dto);
        // Id is needed for the cover key's prefix check, so the row exists before the cover is verified.
        articleRepository.saveAndFlush(article);
        applyCover(article, dto.getCoverStorageKey());
        return AdminArticleDto.from(articleRepository.save(article), mediaUrlResolver);
    }

    @Transactional
    public AdminArticleDto update(long id, ArticleUpsertDto dto) {
        Article article = find(id);
        String requestedSlug = dto.getSlug() == null ? "" : dto.getSlug().strip();
        if (!requestedSlug.isEmpty() && !requestedSlug.equals(article.getSlug())) {
            article.changeSlug(checkedSlug(requestedSlug, id));
        }
        apply(article, dto);
        applyCover(article, dto.getCoverStorageKey());
        return AdminArticleDto.from(articleRepository.save(article), mediaUrlResolver);
    }

    @Transactional
    public AdminArticleDto publish(long id) {
        Article article = find(id);
        article.publish(LocalDateTime.now(clock));
        return AdminArticleDto.from(articleRepository.save(article), mediaUrlResolver);
    }

    @Transactional
    public AdminArticleDto unpublish(long id) {
        Article article = find(id);
        article.unpublish(LocalDateTime.now(clock));
        return AdminArticleDto.from(articleRepository.save(article), mediaUrlResolver);
    }

    @Transactional(readOnly = true)
    public AdminArticleDto getAdmin(long id) {
        return AdminArticleDto.from(find(id), mediaUrlResolver);
    }

    @Transactional(readOnly = true)
    public List<AdminArticleDto> listAdmin() {
        return articleRepository.findAll(Sort.by(Sort.Direction.DESC, "updatedAt")).stream()
                .map(a -> AdminArticleDto.from(a, mediaUrlResolver)).toList();
    }

    @Transactional
    public void delete(long id) {
        Article article = find(id);
        articleRepository.delete(article);
        mediaStorageService.deleteAfterCommit(article.getCoverStorageKey());
    }

    @Transactional(readOnly = true)
    public PresignUploadResponseDto presignMedia(long id, ArticleMediaPresignDto dto) {
        requireExists(id);
        return PresignUploadResponseDto.from(mediaStorageService.presignUpload(
                dto.getKind().purpose(), id, dto.getContentType(), dto.getContentLength()));
    }

    /** Clears the pending tag on an inline image so the 24h lifecycle rule can't delete it. */
    @Transactional(readOnly = true)
    public ConfirmedMediaDto confirmImage(long id, String key) {
        requireExists(id);
        mediaStorageService.verifyUploaded(key, MediaPurpose.ARTICLE_IMAGE, id);
        return new ConfirmedMediaDto(key, mediaUrlResolver.resolve(key));
    }

    Article find(long id) {
        return articleRepository.findById(id)
                .orElseThrow(() -> new ArticleNotFoundException("Article not found: " + id));
    }

    private void requireExists(long id) {
        if (!articleRepository.existsById(id)) {
            throw new ArticleNotFoundException("Article not found: " + id);
        }
    }

    /** Copies every editable field. Cover is handled separately because it touches S3. */
    private void apply(Article article, ArticleUpsertDto dto) {
        article.setTitle(dto.getTitle().strip());
        article.setSummary(dto.getSummary() == null ? "" : dto.getSummary().strip());
        article.setBodyMarkdown(dto.getBodyMarkdown() == null ? "" : dto.getBodyMarkdown());
        article.setCoverAlt(blankToNull(dto.getCoverAlt()));
        article.setMetaTitle(blankToNull(dto.getMetaTitle()));
        article.setMetaDescription(blankToNull(dto.getMetaDescription()));
        article.setAuthorName(dto.getAuthorName() == null || dto.getAuthorName().isBlank()
                ? DEFAULT_AUTHOR : dto.getAuthorName().strip());
        article.getFaqs().clear();
        if (dto.getFaqs() != null) {
            dto.getFaqs().forEach(f -> article.getFaqs().add(new ArticleFaq(f.getQuestion().strip(), f.getAnswer().strip())));
        }
        List<Long> brandIds = distinct(dto.getBrandIds());
        if (brandPartnerRepository.findAllById(brandIds).size() != brandIds.size()) {
            throw new IllegalArgumentException("Unknown brand id in brandIds: " + brandIds);
        }
        // Replaced, not mutated: Hibernate updates a mutated ordered list row by row, and the
        // intermediate states (e.g. a swap) violate UNIQUE (article_id, brand_partner_id).
        article.setBrandIds(new ArrayList<>(brandIds));
        List<Long> productIds = distinct(dto.getProductIds());
        if (productRepository.findAllById(productIds).size() != productIds.size()) {
            throw new IllegalArgumentException("Unknown product id in productIds: " + productIds);
        }
        article.setProductIds(new ArrayList<>(productIds));
        article.setUpdatedAt(LocalDateTime.now(clock));
    }

    /** A changed cover key must belong to this article; the replaced cover is deleted from S3 after commit. */
    private void applyCover(Article article, String newKey) {
        String oldKey = article.getCoverStorageKey();
        if (Objects.equals(oldKey, newKey)) {
            return;
        }
        if (newKey != null && !newKey.isBlank()) {
            mediaStorageService.verifyUploaded(newKey, MediaPurpose.ARTICLE_COVER, article.getId());
            article.setCoverStorageKey(newKey);
        } else {
            article.setCoverStorageKey(null);
        }
        mediaStorageService.deleteAfterCommit(oldKey);
    }

    private String newSlug(ArticleUpsertDto dto) {
        if (dto.getSlug() != null && !dto.getSlug().isBlank()) {
            return checkedSlug(dto.getSlug().strip(), null);
        }
        String base = ArticleSlugs.fromTitle(dto.getTitle());
        if (base.isEmpty()) {
            throw new IllegalArgumentException("Cannot derive a slug from the title; provide a slug");
        }
        String slug = base;
        for (int n = 2; isTaken(slug, null); n++) {
            slug = base + "-" + n;
        }
        return slug;
    }

    /** An explicit slug must already be in canonical form and free. */
    private String checkedSlug(String slug, Long selfId) {
        if (!ArticleSlugs.isValid(slug)) {
            throw new IllegalArgumentException("slug must be lowercase letters, digits and hyphens, max "
                    + ArticleSlugs.MAX_LENGTH + " characters: " + slug);
        }
        if (isTaken(slug, selfId)) {
            throw new IllegalStateException("slug already in use: " + slug);
        }
        return slug;
    }

    private boolean isTaken(String slug, Long selfId) {
        return RESERVED_SLUGS.contains(slug)
                || (selfId == null ? articleRepository.existsBySlug(slug)
                        : articleRepository.existsBySlugAndIdNot(slug, selfId));
    }

    private static List<Long> distinct(List<Long> ids) {
        return ids == null ? List.of() : List.copyOf(new LinkedHashSet<>(ids));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
