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

/** #109 SQLite 存量库旧表幂等清理测试（内存库）。 */
class PortableSchemaMigrationLegacyDropTest {

    @Test
    void 旧库三张遗留表被幂等删除且新库无异常() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE user_setting (user_id INTEGER PRIMARY KEY)");
                st.execute("CREATE TABLE learn_dict_api_word (id INTEGER PRIMARY KEY)");
                st.execute("CREATE TABLE redeem_code (id INTEGER PRIMARY KEY)");
                st.execute("CREATE TABLE user_bind (id INTEGER PRIMARY KEY)");
            }
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(conn, true));
            PortableSchemaMigration migration = new PortableSchemaMigration(jdbc);
            migration.run(null);
            migration.run(null);
            List<String> tables = tables(jdbc);
            assertFalse(tables.contains("learn_dict_api_word"), tables.toString());
            assertFalse(tables.contains("redeem_code"), tables.toString());
            assertFalse(tables.contains("user_bind"), tables.toString());
            assertTrue(tables.contains("user_setting"), tables.toString());
        }
    }

    private static List<String> tables(JdbcTemplate jdbc) {
        return new ArrayList<>(jdbc.query("SELECT name FROM sqlite_master WHERE type='table'", (ResultSet rs, int i) -> rs.getString(1)));
    }
}