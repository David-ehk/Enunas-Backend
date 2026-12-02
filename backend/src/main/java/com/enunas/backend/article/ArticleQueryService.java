package com.enunas.backend.article;

import com.enunas.backend.article.dto.ArticleCardDto;
import com.enunas.backend.article.dto.ArticleDetailDto;
import com.enunas.backend.article.dto.ArticleSitemapEntryDto;
import com.enunas.backend.article.dto.FaqDto;
import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandPartnerRepository;
import com.enunas.backend.brandpartner.BrandStatus;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.product.ProductRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Public, unauthenticated article reads. Only PUBLISHED articles exist here; linked brands are
 * limited to ACTIVE ones (same gate as the public brand profile) and linked products to
 * storefront-visible ones (same gate as the curation rails).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ArticleQueryService {

    static final int MAX_PAGE_SIZE = 50;

    private final ArticleRepository articleRepository;
    private final BrandPartnerRepository brandPartnerRepository;
    private final ProductRepository productRepository;
    private final MediaUrlResolver mediaUrlResolver;

    /** {@code brandSlug} null = all articles; an unknown or inactive brand yields an empty page. */
    public Page<ArticleCardDto> list(String brandSlug, int page, int size) {
        PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE));
        Page<Article> articles;
        if (brandSlug == null || brandSlug.isBlank()) {
            articles = articleRepository.findPublished(pageable);
        } else {
            Long brandId = brandPartnerRepository.findBySlugAndStatus(brandSlug, BrandStatus.ACTIVE)
                    .map(BrandPartner::getId).orElse(null);
            articles = brandId == null ? Page.empty(pageable) : articleRepository.findPublishedByBrand(brandId, pageable);
        }
        Map<Long, BrandPartner> brands = activeBrands(articles.getContent().stream()
                .flatMap(a -> a.brandIdsInOrder().stream()).collect(Collectors.toSet()));
        return articles.map(a -> new ArticleCardDto(a.getSlug(), a.getTitle(), a.getSummary(),
                mediaUrlResolver.resolve(a.getCoverStorageKey()), a.getCoverAlt(), a.getPublishedAt(), a.getUpdatedAt(),
                visibleBrands(a, brands).stream().map(b -> new ArticleCardDto.BrandRef(b.getBrandName(), b.getSlug())).toList()));
    }

    public ArticleDetailDto detail(String slug) {
        Article a = articleRepository.findBySlugAndStatus(slug, ArticleStatus.PUBLISHED)
                .orElseThrow(() -> new ArticleNotFoundException("Article not found: " + slug));
        List<BrandPartner> brands = visibleBrands(a, activeBrands(Set.copyOf(a.brandIdsInOrder())));
        List<Long> productIds = a.productIdsInOrder();
        Set<Long> visibleProducts = productIds.isEmpty() ? Set.of()
                : productRepository.findStorefrontVisibleIds(productIds);
        return new ArticleDetailDto(a.getSlug(), a.getTitle(), a.getSummary(), a.getBodyMarkdown(),
                mediaUrlResolver.resolve(a.getCoverStorageKey()), a.getCoverAlt(),
                a.getMetaTitle(), a.getMetaDescription(), a.getAuthorName(), a.getPublishedAt(), a.getUpdatedAt(),
                a.getFaqs().stream().map(f -> new FaqDto(f.getQuestion(), f.getAnswer())).toList(),
                brands.stream().map(b -> new ArticleDetailDto.BrandLinkDto(b.getBrandName(), b.getSlug(),
                        mediaUrlResolver.resolve(b.getLogoStorageKey()), b.getWebsiteUrl(),
                        b.getInstagramHandle(), b.getTiktokHandle())).toList(),
                productIds.stream().filter(visibleProducts::contains).toList());
    }

    public List<ArticleSitemapEntryDto> sitemap() {
        return articleRepository.findSitemapEntries();
    }

    private Map<Long, BrandPartner> activeBrands(Set<Long> ids) {
        return ids.isEmpty() ? Map.of()
                : brandPartnerRepository.findByIdInAndStatus(ids, BrandStatus.ACTIVE).stream()
                        .collect(Collectors.toMap(BrandPartner::getId, Function.identity()));
    }

    /** The article's own brand order, minus brands that are not publicly visible. */
    private static List<BrandPartner> visibleBrands(Article a, Map<Long, BrandPartner> active) {
        return a.brandIdsInOrder().stream().map(active::get).filter(Objects::nonNull).toList();
    }
}
