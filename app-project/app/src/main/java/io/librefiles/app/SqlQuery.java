package io.librefiles.app;

import java.io.IOException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Accept a single, bounded SELECT on a known table. Never execute the supplied SQL string. */
final class SqlQuery {
    private static final Pattern SELECT = Pattern.compile(
            "(?i)^\\s*SELECT\\s+\\*\\s+FROM\\s+([a-z_][a-z0-9_]*)"
            + "(?:\\s+WHERE\\s+([a-z_][a-z0-9_]*)\\s*=\\s*('(?:[^']|'')*'|-?\\d+))?"
            + "(?:\\s+LIMIT\\s+(\\d{1,2}))?\\s*;?\\s*$");
    final String table;
    final String column;
    final String[] arguments;
    final int limit;

    SqlQuery(String table) {
        this(table, null, null, 50);
    }

    private SqlQuery(String table, String column, String value, int limit) {
        this.table = table;
        this.column = column;
        arguments = value == null ? null : new String[]{value};
        this.limit = limit;
    }

    static String quote(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    static SqlQuery parse(String input, List<String> tables) throws IOException {
        if (input.length() > 512) throw new IOException("Query too long.");
        Matcher m = SELECT.matcher(input);
        if (!m.matches() || !tables.contains(m.group(1))) throw new IOException("Use a listed table.");
        int limit = m.group(4) == null ? 50 : Integer.parseInt(m.group(4));
        if (limit < 1 || limit > 50) throw new IOException("Limit: 1–50.");
        String value = m.group(3);
        if (value != null && value.startsWith("'")) {
            value = value.substring(1, value.length() - 1).replace("''", "'");
        }
        return new SqlQuery(m.group(1), m.group(2), value, limit);
    }

    String sql(List<String> columns, boolean withId) throws IOException {
        if (column != null && !columns.contains(column)) throw new IOException("Unknown filter column.");
        String predicate = column == null ? "" : " WHERE " + quote(column) + " = ?";
        return "SELECT " + (withId ? "rowid, " : "") + "* FROM " + quote(table) + predicate + " LIMIT " + limit;
    }
}
