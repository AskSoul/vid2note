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
 * 任务来源字段存量库迁移（2026-12-26，无 Flyway）：
 * 1. video_task 补 task_origin 列（默认 manual）；
 * 2. 仅在本次新补列时按 subscription_video.task_id / collection_video.task_id 回填来源
 *    （避免重启时把「复用为手动任务」的 manual 任务再次改写）；
 * 3. 已被取消订阅且无关联记录的旧任务无法追溯，保持 manual。
 * 幂等：按 information_schema 检查列是否存在；回滚：ALTER TABLE video_task DROP COLUMN task_origin;
 * 独立于 SchemaMigration（该文件已超 800 行门禁基线，不再继续变大）。
 */
@Component
@Profile("!portable")
@Order(3)
public class TaskOriginSchemaMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(TaskOriginSchemaMigration.class);

    private static final String ADD_COLUMN_DDL = "ALTER TABLE video_task ADD COLUMN task_origin VARCHAR(16) "
            + "NOT NULL DEFAULT 'manual' COMMENT '任务来源：manual=工作台普通任务 channel=频道订阅 collection=合集订阅' "
            + "AFTER skip_summary";

    private final JdbcTemplate jdbc;

    public TaskOriginSchemaMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!addColumnIfMissing()) return;
        backfillOrigin("channel", "subscription_video");
        backfillOrigin("collection", "collection_video");
    }

    private boolean addColumnIfMissing() {
        try {
            List<Object> found = jdbc.query(
                    "SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'video_task' "
                            + "AND COLUMN_NAME = 'task_origin'",
                    (rs, i) -> 1);
            if (!found.isEmpty()) return false;
            jdbc.execute(ADD_COLUMN_DDL);
            log.info("已补列: video_task.task_origin");
            return true;
        } catch (Exception e) {
            log.warn("任务来源列检查/补齐失败（下次启动重试）: {}", e.getMessage());
            return false;
        }
    }

    private void backfillOrigin(String origin, String relationTable) {
        try {
            int n = jdbc.update("UPDATE video_task SET task_origin = ? WHERE task_origin = 'manual' "
                    + "AND id IN (SELECT DISTINCT task_id FROM " + relationTable + " WHERE task_id IS NOT NULL)",
                    origin);
            if (n > 0) log.info("任务来源回填 {}: {} 条", origin, n);
        } catch (Exception e) {
            log.warn("任务来源回填失败（{} <- {}）: {}", origin, relationTable, e.getMessage());
        }
    }
}
