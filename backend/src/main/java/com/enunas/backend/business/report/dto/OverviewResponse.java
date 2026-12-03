package com.enunas.backend.business.report.dto;

import java.util.List;

public record OverviewResponse(String from, String to, List<MonthOverview> months, BreakEven breakEven) {}
