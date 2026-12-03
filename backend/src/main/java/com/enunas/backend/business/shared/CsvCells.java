package com.enunas.backend.business.shared;

/** CSV cell escaping, including neutralising spreadsheet formulas. */
public final class CsvCells {

    private CsvCells() {}

    /** Numeric cell: no formula prefix, so negatives stay numbers. */
    public static String number(java.math.BigDecimal n) {
        return n == null ? "" : n.toPlainString();
    }

    public static String cell(String text) {
        if (text == null) return "";
        String t = text;
        if (!t.isEmpty() && "=+-@\t\r".indexOf(t.charAt(0)) >= 0) t = "'" + t;
        if (t.contains(",") || t.contains("\"") || t.contains("\n") || t.contains("\r")) {
            t = "\"" + t.replace("\"", "\"\"") + "\"";
        }
        return t;
    }
}
