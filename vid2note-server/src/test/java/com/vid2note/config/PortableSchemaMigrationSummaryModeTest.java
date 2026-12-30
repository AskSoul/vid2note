package com.vid2note.config;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** 便携版 SQLite summary_mode 补列迁移测试（内存库，幂等）。 */
class PortableSchemaMigrationSummaryModeTest {

    @Test
    void 给user_setting补summary_mode且幂等() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE user_setting (user_id INTEGER PRIMARY KEY)");
            }
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(conn, true));
            PortableSchemaMigration migration = new PortableSchemaMigration(jdbc);
            migration.run(null);
            assertTrue(hasColumn(jdbc, "user_setting", "summary_mode"));
            migration.run(null);
            assertTrue(hasColumn(jdbc, "user_setting", "summary_mode"));
        }
    }

    private static boolean hasColumn(JdbcTemplate jdbc, String table, String col) {
        List<String> names = jdbc.query("PRAGMA table_info(" + table + ")", (rs, i) -> rs.getString("name"));
        return names.stream().anyMatch(col::equalsIgnoreCase);
    }
}
