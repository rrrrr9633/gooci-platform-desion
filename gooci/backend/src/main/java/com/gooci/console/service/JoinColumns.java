package com.gooci.console.service;

import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;

/** Expands only the qualified column markers used in workbench joins. */
final class JoinColumns {
    private static final Pattern COLUMN = Pattern.compile("\\{([a-z]\\.[A-Z_]+)}");

    private JoinColumns() {}

    static String sql(JdbcTemplate db, String template) {
        return COLUMN.matcher(template).replaceAll("$1");
    }
}
