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
 * 总结方式字段存量库迁移（2026-12-28，无 Flyway）：
 * user_setting 补 summary_mode 列（NULL/full=全文单次默认，chunked=分段摘要）；幂等按 information_schema 检查；
 * 回滚：ALTER TABLE user_setting DROP COLUMN summary_mode;
 * 独立于已超 800 行的 SchemaMigration。
 */
@Component
@Profile("!portable")
@Order(3)
public class SummaryModeSchemaMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SummaryModeSchemaMigration.class);

    private static final String DDL = "ALTER TABLE user_setting ADD COLUMN summary_mode VARCHAR(16) NULL "
            + "COMMENT '总结方式：NULL/full=全文单次（默认），chunked=分段摘要' AFTER summary_ts_mode";

    private final JdbcTemplate jdbc;

    public SummaryModeSchemaMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            List<Object> found = jdbc.query(
                    "SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? "
                            + "AND COLUMN_NAME = 'summary_mode'",
                    (rs, i) -> 1, "user_setting");
            if (found.isEmpty()) {
                jdbc.execute(DDL);
                log.info("已补列: user_setting.summary_mode");
            }
        } catch (Exception e) {
            log.warn("总结方式列检查/补齐失败（下次启动重试）: {} -> {}", "user_setting", e.getMessage());
        }
    }
}
