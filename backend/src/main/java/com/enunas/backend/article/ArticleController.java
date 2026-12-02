package com.enunas.backend.article;

import com.enunas.backend.article.dto.ArticleCardDto;
import com.enunas.backend.article.dto.ArticleDetailDto;
import com.enunas.backend.article.dto.ArticleSitemapEntryDto;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Public article reads for the storefront blog. A literal {@code /sitemap} beats {@code /{slug}}. */
@RestController
@RequestMapping("/articles")
@RequiredArgsConstructor
public class ArticleController {

    private final ArticleQueryService queryService;

    @GetMapping
    public Page<ArticleCardDto> list(@RequestParam(required = false) String brandSlug,
                                     @RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "12") int size) {
        return queryService.list(brandSlug, page, size);
    }

    @GetMapping("/sitemap")
    public List<ArticleSitemapEntryDto> sitemap() {
        return queryService.sitemap();
    }

    @GetMapping("/{slug}")
    public ArticleDetailDto detail(@PathVariable String slug) {
        return queryService.detail(slug);
    }
}
