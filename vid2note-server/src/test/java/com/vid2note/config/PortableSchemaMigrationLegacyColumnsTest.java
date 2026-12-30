package com.vid2note.config;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #112 SQLite 存量库零引用旧列幂等清理测试（内存库）。 */
class PortableSchemaMigrationLegacyColumnsTest {

    @Test
    void 旧库零引用旧列被幂等删除且保留列仍在() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE user_setting (user_id INTEGER PRIMARY KEY, "
                        + "summary_content_tpl TEXT, quote_config TEXT, summary_reading_tpl TEXT, summary_glance_tpl TEXT, "
                        + "dict_api_enabled INTEGER, dict_api_platform TEXT, dict_api_key TEXT, dict_api_secret_enc BLOB, "
                        + "dict_provider TEXT, llm_no_thinking INTEGER NOT NULL DEFAULT 0)");
                st.execute("CREATE TABLE \"user\" (id INTEGER PRIMARY KEY, account_id TEXT, "
                        + "password_hash TEXT NOT NULL, tier TEXT, role TEXT, expires_at DATETIME, "
                        + "must_change_password INTEGER NOT NULL DEFAULT 0)");
            }
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(conn, true));
            PortableSchemaMigration migration = new PortableSchemaMigration(jdbc);
            migration.run(null);
            migration.run(null);
            List<String> userCols = cols(jdbc, "user");
            List<String> setCols = cols(jdbc, "user_setting");
            assertFalse(userCols.contains("password_hash"), userCols.toString());
            assertFalse(userCols.contains("tier"), userCols.toString());
            assertTrue(userCols.contains("account_id") && userCols.contains("role")
                    && userCols.contains("expires_at") && userCols.contains("must_change_password"), userCols.toString());
            for (String dropped : List.of("summary_content_tpl", "quote_config", "summary_reading_tpl",
                    "summary_glance_tpl", "dict_api_enabled", "dict_api_platform", "dict_api_key", "dict_api_secret_enc")) {
                assertFalse(setCols.contains(dropped), dropped);
            }
            assertTrue(setCols.contains("dict_provider") && setCols.contains("llm_no_thinking"), setCols.toString());
        }
    }

    private static List<String> cols(JdbcTemplate jdbc, String table) {
        return new ArrayList<>(jdbc.query("PRAGMA table_info(" + table + ")",
                (ResultSet rs, int i) -> rs.getString("name")));
    }
}