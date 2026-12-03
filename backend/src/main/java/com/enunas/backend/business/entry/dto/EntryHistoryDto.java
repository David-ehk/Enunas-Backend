package com.enunas.backend.business.entry.dto;

import java.time.LocalDateTime;

public record EntryHistoryDto(LocalDateTime changedAt, String adminEmail, String action, String previousValues) {}
