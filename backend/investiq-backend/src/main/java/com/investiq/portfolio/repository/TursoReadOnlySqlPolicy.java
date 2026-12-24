package com.investiq.portfolio.repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class TursoReadOnlySqlPolicy {
    private static final Set<String> MAIN_READ_OPERATIONS = Set.of(
        "SELECT",
        "INSERT",
        "UPDATE",
        "DELETE",
        "REPLACE"
    );
    private static final Set<String> SAFE_SCALAR_PRAGMAS = Set.of(
        "DATABASE_LIST",
        "PAGE_COUNT",
        "PAGE_SIZE",
        "FREELIST_COUNT",
        "SCHEMA_VERSION",
        "USER_VERSION",
        "COMPILE_OPTIONS",
        "FOREIGN_KEYS"
    );
    private static final Pattern SAFE_SCALAR_PRAGMA = Pattern.compile(
        "(?i)^\\s*PRAGMA\\s+(?:(?:main|temp)\\s*\\.\\s*)?"
            + "(database_list|page_count|page_size|freelist_count|schema_version|"
            + "user_version|compile_options|foreign_keys)\\s*$"
    );
    private static final Pattern SAFE_METADATA_PRAGMA = Pattern.compile(
        "(?i)^\\s*PRAGMA\\s+(?:(?:main|temp)\\s*\\.\\s*)?"
            + "(table_info|table_xinfo|index_list|index_info|index_xinfo|foreign_key_list)"
            + "\\s*\\(\\s*(?:[A-Za-z_][A-Za-z0-9_$]*|"
            + "\"(?:\"\"|[^\"])*\"|'(?:''|[^'])*'|`[^`]*`|\\[[^]]+\\])\\s*\\)\\s*$"
    );

    private TursoReadOnlySqlPolicy() {
    }

    static void requireAllowed(String sql) {
        if (!allows(sql)) {
            throw new IllegalStateException(
                "Turso read-only mode rejected a non-read-only SQL statement."
            );
        }
    }

    static boolean allows(String sql) {
        SqlScan scan = scan(sql);
        if (scan == null) {
            return false;
        }

        List<String> topLevelWords = scan.topLevelWords();
        if (topLevelWords.isEmpty()) {
            return false;
        }

        String firstWord = topLevelWords.get(0);
        if ("SELECT".equals(firstWord)) {
            return true;
        }
        if ("WITH".equals(firstWord)) {
            return topLevelWords.stream()
                .skip(1)
                .filter(MAIN_READ_OPERATIONS::contains)
                .findFirst()
                .filter("SELECT"::equals)
                .isPresent();
        }
        if (!"PRAGMA".equals(firstWord)) {
            return false;
        }

        String pragma = scan.sqlWithoutTerminator();
        return SAFE_SCALAR_PRAGMA.matcher(pragma).matches()
            || SAFE_METADATA_PRAGMA.matcher(pragma).matches();
    }

    private static SqlScan scan(String sql) {
        if (sql == null || sql.isBlank()) {
            return null;
        }

        StringBuilder normalized = new StringBuilder(sql.length());
        List<String> topLevelWords = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        boolean lineComment = false;
        boolean blockComment = false;
        boolean semicolon = false;

        for (int i = 0; i < sql.length(); i++) {
            char current = sql.charAt(i);
            char next = i + 1 < sql.length() ? sql.charAt(i + 1) : 0;

            if (lineComment) {
                if (current == '\n' || current == '\r') {
                    lineComment = false;
                    normalized.append(current);
                }
                continue;
            }
            if (blockComment) {
                if (current == '*' && next == '/') {
                    blockComment = false;
                    normalized.append(' ');
                    i++;
                }
                continue;
            }
            if (quote != 0) {
                normalized.append(current);
                if (current == quote) {
                    if ((quote == '\'' || quote == '"' || quote == '`')
                        && next == quote) {
                        normalized.append(next);
                        i++;
                    } else {
                        quote = 0;
                    }
                } else if (quote == '[' && current == ']' && next == ']') {
                    normalized.append(next);
                    i++;
                } else if (quote == '[' && current == ']') {
                    quote = 0;
                }
                continue;
            }
            if (current == '-' && next == '-') {
                lineComment = true;
                normalized.append(' ');
                i++;
                continue;
            }
            if (current == '/' && next == '*') {
                blockComment = true;
                normalized.append(' ');
                i++;
                continue;
            }
            if (semicolon) {
                if (!Character.isWhitespace(current)) {
                    return null;
                }
                normalized.append(current);
                continue;
            }
            if (current == '\'' || current == '"' || current == '`') {
                quote = current;
                normalized.append(current);
                continue;
            }
            if (current == '[') {
                quote = '[';
                normalized.append(current);
                continue;
            }
            if (current == ';') {
                semicolon = true;
                normalized.append(current);
                continue;
            }
            if (current == '(') {
                depth++;
                normalized.append(current);
                continue;
            }
            if (current == ')') {
                if (--depth < 0) {
                    return null;
                }
                normalized.append(current);
                continue;
            }
            if (Character.isLetter(current) || current == '_') {
                int start = i;
                while (i + 1 < sql.length()) {
                    char wordChar = sql.charAt(i + 1);
                    if (!Character.isLetterOrDigit(wordChar)
                        && wordChar != '_'
                        && wordChar != '$') {
                        break;
                    }
                    i++;
                }
                String word = sql.substring(start, i + 1)
                    .toUpperCase(Locale.ROOT);
                normalized.append(sql, start, i + 1);
                if (depth == 0) {
                    topLevelWords.add(word);
                }
                continue;
            }
            normalized.append(current);
        }

        if (quote != 0 || blockComment || depth != 0) {
            return null;
        }

        String normalizedSql = normalized.toString().strip();
        String withoutTerminator = semicolon
            ? normalizedSql.substring(0, normalizedSql.length() - 1).stripTrailing()
            : normalizedSql;
        return new SqlScan(withoutTerminator, List.copyOf(topLevelWords));
    }

    private record SqlScan(String sqlWithoutTerminator, List<String> topLevelWords) {
    }
}
