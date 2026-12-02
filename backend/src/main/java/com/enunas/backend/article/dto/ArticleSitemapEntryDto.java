package com.enunas.backend.article.dto;

import java.time.LocalDateTime;

public record ArticleSitemapEntryDto(String slug, LocalDateTime updatedAt) {}
