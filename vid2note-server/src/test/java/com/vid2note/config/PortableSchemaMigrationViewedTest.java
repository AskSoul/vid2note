package com.vid2note.config;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** 便携版 SQLite viewed_at 补列迁移测试（内存库）。 */
class PortableSchemaMigrationViewedTest {

    @Test
    void 给订阅和合集视频表补viewed_at且幂等() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE subscription_video (id INTEGER PRIMARY KEY AUTOINCREMENT, task_id INTEGER)");
                st.execute("CREATE TABLE collection_video (id INTEGER PRIMARY KEY AUTOINCREMENT, task_id INTEGER)");
            }
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(conn, true));
            PortableSchemaMigration migration = new PortableSchemaMigration(jdbc);
            migration.run(null);
            assertTrue(hasColumn(jdbc, "subscription_video", "viewed_at"));
            assertTrue(hasColumn(jdbc, "collection_video", "viewed_at"));
            migration.run(null);
            assertTrue(hasColumn(jdbc, "subscription_video", "viewed_at"));
        }
    }

    private static boolean hasColumn(JdbcTemplate jdbc, String table, String col) {
        List<String> names = jdbc.query("PRAGMA table_info(" + table + ")", (rs, i) -> rs.getString("name"));
        return names.stream().anyMatch(col::equalsIgnoreCase);
    }
}
