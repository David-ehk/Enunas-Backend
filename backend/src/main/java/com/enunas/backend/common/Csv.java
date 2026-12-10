package com.enunas.backend.common;

import java.util.List;

/** RFC-4180 CSV serialisation shared by the admin exports. */
public final class Csv {

    private Csv() {}

    public static String toCsv(List<String> header, List<List<String>> rows) {
        StringBuilder sb = new StringBuilder();
        append(sb, header);
        rows.forEach(r -> append(sb, r));
        return sb.toString();
    }

    private static void append(StringBuilder sb, List<String> fields) {
        sb.append(String.join(",", fields.stream().map(Csv::esc).toList())).append("\r\n");
    }

    /** Quote fields containing a comma, quote, CR or LF; double inner quotes. */
    private static String esc(String v) {
        String s = v == null ? "" : v;
        if (s.contains("\"") || s.contains(",") || s.contains("\n") || s.contains("\r")) {
            s = "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }
}
