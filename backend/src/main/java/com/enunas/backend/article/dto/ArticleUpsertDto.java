package com.enunas.backend.article.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/** Admin create / full-replace body. Omitted lists mean "empty", omitted slug means "keep / generate". */
@Data
public class ArticleUpsertDto {

    @Size(max = 160)
    private String slug;

    @NotBlank
    @Size(max = 200)
    private String title;

    @Size(max = 500)
    private String summary;

    private String bodyMarkdown;

    @Size(max = 512)
    private String coverStorageKey;

    @Size(max = 300)
    private String coverAlt;

    @Size(max = 70)
    private String metaTitle;

    @Size(max = 160)
    private String metaDescription;

    @Size(max = 120)
    private String authorName;

    @Valid
    private List<@NotNull @Valid Faq> faqs;

    private List<@NotNull Long> brandIds;

    private List<@NotNull Long> productIds;

    @Data
    public static class Faq {
        @NotBlank
        @Size(max = 300)
        private String question;

        @NotBlank
        private String answer;
    }
}
