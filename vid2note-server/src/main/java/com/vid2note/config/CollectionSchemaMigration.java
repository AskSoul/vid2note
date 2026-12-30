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
 * 合集订阅存量库迁移（2026-12-26，无 Flyway）：只新增两张独立表，不改 creator_subscription / subscription_video。
 * 幂等：按 information_schema 检查表是否存在；回滚：DROP TABLE collection_video; DROP TABLE collection_subscription;
 * 独立于 SchemaMigration（该文件已超 800 行门禁基线，不再继续变大）。
 */
@Component
@Profile("!portable")
@Order(2)
public class CollectionSchemaMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(CollectionSchemaMigration.class);

    private final JdbcTemplate jdbc;

    public CollectionSchemaMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final String SUB_DDL = "CREATE TABLE IF NOT EXISTS collection_subscription ("
            + "id BIGINT NOT NULL AUTO_INCREMENT, "
            + "user_id BIGINT NOT NULL COMMENT '合集订阅归属用户', "
            + "platform VARCHAR(20) NOT NULL COMMENT 'bilibili / youtube', "
            + "collection_type VARCHAR(20) NOT NULL COMMENT 'bilibili: season/series；youtube: playlist', "
            + "collection_id VARCHAR(255) NOT NULL COMMENT '平台合集/列表 ID', "
            + "collection_name VARCHAR(255) NULL, "
            + "owner_uid VARCHAR(255) NULL COMMENT '作者/频道 ID', "
            + "owner_name VARCHAR(255) NULL, "
            + "cover VARCHAR(1024) NULL, "
            + "source_url VARCHAR(1024) NULL, "
            + "enabled TINYINT NOT NULL DEFAULT 1, "
            + "last_checked_at DATETIME NULL, "
            + "last_result VARCHAR(512) NULL, "
            + "backoff_until DATETIME NULL, "
            + "baseline_done TINYINT NOT NULL DEFAULT 0, "
            + "last_pruned_at DATETIME NULL, "
            + "last_pruned_id BIGINT NULL, "
            + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
            + "updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
            + "PRIMARY KEY (id), "
            + "UNIQUE KEY uk_colsub_user_target (user_id, platform, collection_type, collection_id), "
            + "KEY idx_colsub_user (user_id)"
            + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='合集订阅（2026-12-26）'";

    private static final String VIDEO_DDL = "CREATE TABLE IF NOT EXISTS collection_video ("
            + "id BIGINT NOT NULL AUTO_INCREMENT, "
            + "collection_subscription_id BIGINT NOT NULL, "
            + "video_id VARCHAR(128) NOT NULL, "
            + "video_url VARCHAR(1024) NULL, "
            + "title VARCHAR(512) NULL, "
            + "duration DECIMAL(10,2) NULL, "
            + "cover VARCHAR(1024) NULL, "
            + "published_at DATETIME NULL, "
            + "entry_index INT NULL COMMENT '合集/播放列表内顺序（0-based）', "
            + "state VARCHAR(16) NOT NULL DEFAULT 'new' COMMENT 'new/queued/skipped/backlog/baseline', "
            + "task_id BIGINT NULL, "
            + "viewed_at DATETIME NULL COMMENT '已查看时间（仅 state=new 有效；NULL=未读）', "
            + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
            + "updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
            + "PRIMARY KEY (id), "
            + "UNIQUE KEY uk_colvideo_sub_video (collection_subscription_id, video_id), "
            + "KEY idx_colvideo_state (state), "
            + "KEY idx_colvideo_sub_state (collection_subscription_id, state)"
            + ") ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='合集订阅条目（2026-12-26）'";

    @Override
    public void run(ApplicationArguments args) {
        ensureTable("collection_subscription", SUB_DDL);
        ensureTable("collection_video", VIDEO_DDL);
    }

    private void ensureTable(String table, String ddl) {
        try {
            List<Object> found = jdbc.query(
                    "SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
                    (rs, i) -> 1, table);
            if (found.isEmpty()) {
                jdbc.execute(ddl);
                log.info("已创建表: {}", table);
            }
        } catch (Exception e) {
            log.warn("合集表检查/创建失败（下次启动重试）: {} -> {}", table, e.getMessage());
        }
    }
}
