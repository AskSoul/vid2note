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
 * 重新生成选项字段存量库迁移（2026-12-28，无 Flyway）：
 * video_task 补 regen_flags 可空列（持久化 targets/forceSummary/forceAsr/forceChunks JSON，
 * DONE 清空、失败/中断保留；旧任务 NULL 行为不变）；幂等按 information_schema 检查；
 * 回滚：ALTER TABLE video_task DROP COLUMN regen_flags;
 * 独立于已超 800 行的 SchemaMigration。
 */
@Component
@Profile("!portable")
@Order(3)
public class TaskRegenFlagsSchemaMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(TaskRegenFlagsSchemaMigration.class);

    private static final String DDL = "ALTER TABLE video_task ADD COLUMN regen_flags TEXT NULL "
            + "COMMENT '重新生成选项 JSON：targets/forceSummary/forceAsr/forceChunks（DONE 清空，失败/中断保留）'";

    private final JdbcTemplate jdbc;

    public TaskRegenFlagsSchemaMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            List<Object> found = jdbc.query(
                    "SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? "
                            + "AND COLUMN_NAME = 'regen_flags'",
                    (rs, i) -> 1, "video_task");
            if (found.isEmpty()) {
                jdbc.execute(DDL);
                log.info("已补列: video_task.regen_flags");
            }
        } catch (Exception e) {
            log.warn("重新生成选项列检查/补齐失败（下次启动重试）: {} -> {}", "video_task", e.getMessage());
        }
    }
}
