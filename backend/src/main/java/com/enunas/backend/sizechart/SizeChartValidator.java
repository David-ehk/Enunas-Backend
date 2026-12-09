package com.enunas.backend.sizechart;

import com.enunas.backend.sizechart.dto.SizeChartRowDto;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The one set of row rules, shared by saving a chart and by checking an AI draft. */
public final class SizeChartValidator {

    private static final BigDecimal MIN = BigDecimal.valueOf(20);
    private static final BigDecimal MAX = BigDecimal.valueOf(250);

    private SizeChartValidator() {
    }

    /** Empty list = valid. A null {@code kind} (unclear draft) skips only the chest/waist requirement. */
    public static List<String> validate(GarmentKind kind, List<SizeChartRowDto> rows) {
        if (rows == null || rows.isEmpty() || rows.size() > 15) {
            return List.of("A size chart needs between 1 and 15 rows");
        }
        List<String> reasons = new ArrayList<>();
        Set<String> sizes = new HashSet<>();
        for (SizeChartRowDto row : rows) {
            if (row == null || row.size() == null || row.size().isBlank()) {
                reasons.add("Every row needs a size");
                continue;
            }
            String size = row.size().trim();
            if (size.length() > 20 || size.contains("<") || size.contains(">")) {
                reasons.add(size + ": size must be at most 20 characters without < or >");
            }
            if (!sizes.add(size.toLowerCase(Locale.ROOT))) {
                reasons.add(size + ": size appears more than once");
            }
            pair(reasons, size, "chest", row.chestMin(), row.chestMax());
            pair(reasons, size, "waist", row.waistMin(), row.waistMax());
            pair(reasons, size, "hips", row.hipsMin(), row.hipsMax());
            range(reasons, size, "shoulders", row.shoulders());
            range(reasons, size, "sleeve", row.sleeve());
            range(reasons, size, "inseam", row.inseam());
            if (kind == GarmentKind.TOP && row.chestMin() == null && row.chestMax() == null) {
                reasons.add(size + ": a TOP chart needs chest on every row");
            }
            if (kind == GarmentKind.BOTTOM && row.waistMin() == null && row.waistMax() == null) {
                reasons.add(size + ": a BOTTOM chart needs waist on every row");
            }
        }
        return reasons;
    }

    private static void pair(List<String> reasons, String size, String name, BigDecimal min, BigDecimal max) {
        range(reasons, size, name + "Min", min);
        range(reasons, size, name + "Max", max);
        if (min != null && max != null && min.compareTo(max) > 0) {
            reasons.add(size + ": " + name + "Min " + min + " is greater than " + name + "Max " + max);
        }
    }

    private static void range(List<String> reasons, String size, String field, BigDecimal value) {
        if (value != null && (value.compareTo(MIN) < 0 || value.compareTo(MAX) > 0)) {
            reasons.add(size + ": " + field + " " + value + " is outside 20-250 cm");
        }
    }
}
