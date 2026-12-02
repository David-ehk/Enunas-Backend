package com.enunas.backend.article;

import com.enunas.backend.product.SlugUtil;

/**
 * Slug rules for articles, on top of {@link SlugUtil#baseSlug} (which must stay identical to the
 * frontend's): no leading/trailing hyphens, and short enough for the VARCHAR(160) column even with
 * a "-NN" de-duplication suffix.
 */
final class ArticleSlugs {

    static final int MAX_LENGTH = 160;
    private static final int MAX_BASE_LENGTH = 150;

    private ArticleSlugs() {}

    static String fromTitle(String title) {
        String slug = SlugUtil.baseSlug(title);
        return trimHyphens(slug.length() > MAX_BASE_LENGTH ? slug.substring(0, MAX_BASE_LENGTH) : slug);
    }

    /** True for a slug that is already in canonical form, i.e. exactly what the system would generate. */
    static boolean isValid(String slug) {
        return !slug.isEmpty() && slug.length() <= MAX_LENGTH
                && slug.equals(SlugUtil.baseSlug(slug)) && slug.equals(trimHyphens(slug));
    }

    private static String trimHyphens(String s) {
        return s.replaceAll("^-+|-+$", "");
    }
}
