package com.dbshield.sdk;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;

/**
 * Traduce el SQL tal como lo escribe una aplicación JDBC al SQL que recibe el motor, solo
 * para revisarlo (lo que se envía no cambia; esa traducción la hace el driver):
 * <ul>
 *   <li>PostgreSQL: {@code ?} → {@code $1, $2...} y {@code ??} → operador {@code ?}
 *       (igual que pgJDBC);</li>
 *   <li>todos: quita las secuencias de escape JDBC ({@code {fn ...}}, {@code {d '...'}},
 *       {@code {ts ...}}, {@code {oj ...}}, {@code {escape ...}}, {@code {call ...}}).</li>
 * </ul>
 * Respeta cadenas, identificadores entre comillas, comentarios y las cadenas {@code $tag$}
 * de PostgreSQL, así que un {@code ?} dentro de un texto no se toca.
 */
final class JdbcSql {
    private JdbcSql() {}

    static String normalize(String sql, Engine engine) {
        boolean pg = engine == Engine.POSTGRESQL;
        boolean mysql = engine == Engine.MYSQL || engine == Engine.MARIADB;
        StringBuilder out = new StringBuilder(sql.length() + 16);
        Deque<String> escapes = new ArrayDeque<>();
        int parameter = 0;
        int n = sql.length();
        int i = 0;
        while (i < n) {
            char c = sql.charAt(i);
            char next = i + 1 < n ? sql.charAt(i + 1) : '\0';
            if (c == '\'' || c == '"' || (mysql && c == '`')) {
                boolean backslash = mysql && c != '`'
                        || pg && c == '\'' && i > 0 && (sql.charAt(i - 1) == 'E' || sql.charAt(i - 1) == 'e')
                                && (i < 2 || !isIdentifier(sql.charAt(i - 2)));
                int end = quoted(sql, i, c, backslash);
                out.append(sql, i, end);
                i = end;
            } else if (c == '-' && next == '-' || mysql && c == '#') {
                int end = sql.indexOf('\n', i);
                end = end < 0 ? n : end;
                out.append(sql, i, end);
                i = end;
            } else if (c == '/' && next == '*') {
                int end = blockComment(sql, i, pg);
                out.append(sql, i, end);
                i = end;
            } else if (pg && c == '$' && (i == 0 || !isIdentifier(sql.charAt(i - 1))) && dollarTag(sql, i) != null) {
                String tag = dollarTag(sql, i);
                int close = sql.indexOf(tag, i + tag.length());
                int end = close < 0 ? n : close + tag.length();
                out.append(sql, i, end);
                i = end;
            } else if (c == '?') {
                if (pg && next == '?') {
                    out.append('?');
                    i += 2;
                } else {
                    out.append(pg ? "$" + (++parameter) : "?");
                    i++;
                }
            } else if (c == '{') {
                String keyword = escapeKeyword(sql, i + 1);
                if (keyword == null) {
                    escapes.push("}");
                    out.append(c);
                    i++;
                } else {
                    escapes.push("");
                    i = skipEscapeKeyword(sql, i + 1, keyword);
                    switch (keyword) {
                        case "call", "?=call" -> out.append(mysql ? "CALL " : "SELECT ");
                        case "escape" -> out.append("ESCAPE ");
                        case "limit" -> out.append("LIMIT ");
                        default -> out.append(' ');
                    }
                }
            } else if (c == '}' && !escapes.isEmpty()) {
                out.append(escapes.pop());
                i++;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static boolean isIdentifier(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /** Fin (exclusivo) de una cadena o identificador que empieza en {@code start}. */
    private static int quoted(String sql, int start, char quote, boolean backslash) {
        int i = start + 1;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (backslash && c == '\\') {
                i += 2;
            } else if (c == quote) {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                    i += 2;
                } else {
                    return i + 1;
                }
            } else {
                i++;
            }
        }
        return sql.length();
    }

    /** PostgreSQL anida comentarios de bloque; MySQL y SQLite no. */
    private static int blockComment(String sql, int start, boolean nested) {
        int depth = 0;
        int i = start;
        while (i + 1 < sql.length()) {
            if (sql.charAt(i) == '/' && sql.charAt(i + 1) == '*') {
                depth = nested ? depth + 1 : 1;
                i += 2;
            } else if (sql.charAt(i) == '*' && sql.charAt(i + 1) == '/') {
                depth--;
                i += 2;
                if (depth == 0) return i;
            } else {
                i++;
            }
        }
        return sql.length();
    }

    /** {@code $$} o {@code $etiqueta$} (no {@code $1}). */
    private static String dollarTag(String sql, int start) {
        int i = start + 1;
        if (i < sql.length() && Character.isDigit(sql.charAt(i))) return null;
        while (i < sql.length() && isIdentifier(sql.charAt(i))) i++;
        return i < sql.length() && sql.charAt(i) == '$' ? sql.substring(start, i + 1) : null;
    }

    private static String escapeKeyword(String sql, int from) {
        String rest = sql.substring(from, Math.min(sql.length(), from + 24)).stripLeading().toLowerCase(Locale.ROOT);
        if (rest.startsWith("?")) {
            String afterMark = rest.substring(1).stripLeading();
            if (afterMark.startsWith("=")) {
                return afterMark.substring(1).stripLeading().startsWith("call") ? "?=call" : null;
            }
            return null;
        }
        for (String keyword : new String[] {"fn", "ts", "d", "t", "oj", "escape", "call", "limit"}) {
            if (rest.startsWith(keyword) && (rest.length() == keyword.length() || !isIdentifier(rest.charAt(keyword.length())))) {
                return keyword;
            }
        }
        return null;
    }

    private static int skipEscapeKeyword(String sql, int from, String keyword) {
        int i = from;
        if (keyword.equals("?=call")) {
            i = sql.indexOf('=', i) + 1;
            keyword = "call";
        }
        while (Character.isWhitespace(sql.charAt(i))) i++;
        return i + keyword.length();
    }
}
