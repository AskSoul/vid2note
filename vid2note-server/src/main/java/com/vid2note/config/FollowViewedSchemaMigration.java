package com.vid2note.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 订阅新视频已查看字段存量库迁移（2026-12-27，无 Flyway）：
 * subscription_video / collection_video 各补 viewed_at 列；幂等按 information_schema 检查；
 * 回滚：ALTER TABLE subscription_video DROP COLUMN viewed_at; ALTER TABLE collection_video DROP COLUMN viewed_at;
 * 独立于已超 800 行的 SchemaMigration。
 */
@Component
@Profile("!portable")
@Order(3)
public class FollowViewedSchemaMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(FollowViewedSchemaMigration.class);

    private static final String SUB_VIEWED_DDL = "ALTER TABLE subscription_video ADD COLUMN viewed_at DATETIME NULL "
            + "COMMENT '已查看时间（仅 state=new 有效；NULL=未读）' AFTER task_id";
    private static final String COL_VIEWED_DDL = "ALTER TABLE collection_video ADD COLUMN viewed_at DATETIME NULL "
            + "COMMENT '已查看时间（仅 state=new 有效；NULL=未读）' AFTER task_id";

    private final JdbcTemplate jdbc;

    public FollowViewedSchemaMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        addColumnIfMissing("subscription_video", SUB_VIEWED_DDL);
        addColumnIfMissing("collection_video", COL_VIEWED_DDL);
    }

    private void addColumnIfMissing(String table, String ddl) {
        try {
            List<Object> found = jdbc.query(
                    "SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? "
                            + "AND COLUMN_NAME = 'viewed_at'",
                    (rs, i) -> 1, table);
            if (found.isEmpty()) {
                jdbc.execute(ddl);
                log.info("已补列: {}.viewed_at", table);
            }
        } catch (Exception e) {
            log.warn("订阅已查看列检查/补齐失败（下次启动重试）: {} -> {}", table, e.getMessage());
        }
    }
}
