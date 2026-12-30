package com.vid2note.config;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 便携版 SQLite task_origin 补列与一次性回填迁移测试（内存库，不依赖真实数据）。 */
class PortableSchemaMigrationTaskOriginTest {

    @Test
    void 补列回填来源且重启不回写已复用的manual任务() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE video_task (id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER NOT NULL)");
                st.execute("CREATE TABLE subscription_video (id INTEGER PRIMARY KEY AUTOINCREMENT, task_id INTEGER)");
                st.execute("CREATE TABLE collection_video (id INTEGER PRIMARY KEY AUTOINCREMENT, task_id INTEGER)");
                st.execute("INSERT INTO video_task (id, user_id) VALUES (1, 1), (2, 1), (3, 1), (4, 1)");
                st.execute("INSERT INTO subscription_video (task_id) VALUES (1)");
                st.execute("INSERT INTO collection_video (task_id) VALUES (2), (3)");
                st.execute("INSERT INTO subscription_video (task_id) VALUES (4)");
            }
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(conn, true));
            PortableSchemaMigration migration = new PortableSchemaMigration(jdbc);
            migration.run(null);

            assertEquals("channel", originOf(jdbc, 1));
            assertEquals("collection", originOf(jdbc, 2));
            assertEquals("collection", originOf(jdbc, 3));
            assertEquals("channel", originOf(jdbc, 4));

            // 模拟频道取消后任务已移入工作台复用为 manual：重启迁移不应再改回 channel
            jdbc.update("UPDATE video_task SET task_origin = 'manual' WHERE id = 1");
            migration.run(null);
            assertEquals("manual", originOf(jdbc, 1));
        }
    }

    private static String originOf(JdbcTemplate jdbc, long id) {
        return jdbc.queryForObject("SELECT task_origin FROM video_task WHERE id = ?", String.class, id);
    }
}
