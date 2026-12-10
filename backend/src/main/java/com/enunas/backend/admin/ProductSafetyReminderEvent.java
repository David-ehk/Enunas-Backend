package com.enunas.backend.admin;

import com.enunas.backend.admin.dto.SafetyIncompleteProductDto;

import java.util.List;

/** Published after the admin's reminder transaction commits. */
public record ProductSafetyReminderEvent(String email, String brandName, String deadline,
                                         List<SafetyIncompleteProductDto> products) {
}
