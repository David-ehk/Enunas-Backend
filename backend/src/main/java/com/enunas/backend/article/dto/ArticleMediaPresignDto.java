package com.enunas.backend.article.dto;

import com.enunas.backend.media.storage.MediaPurpose;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

/** {@code kind} is its own enum so a client can never presign a product or brand purpose here. */
@Data
public class ArticleMediaPresignDto {

    public enum Kind {
        COVER(MediaPurpose.ARTICLE_COVER), IMAGE(MediaPurpose.ARTICLE_IMAGE);

        private final MediaPurpose purpose;

        Kind(MediaPurpose purpose) {
            this.purpose = purpose;
        }

        public MediaPurpose purpose() {
            return purpose;
        }
    }

    @NotNull
    private Kind kind;

    @NotBlank
    private String contentType;

    @Positive
    private long contentLength;
}
