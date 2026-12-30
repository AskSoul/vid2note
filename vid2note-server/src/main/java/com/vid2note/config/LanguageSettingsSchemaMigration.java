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
 * 语言设置字段存量库迁移（2026-12-28，无 Flyway）：
 * user_setting 补 learn_second_lang（第二语言，NULL=en）与 summary_video_language_default（0/1，默认 0=第一语言）；
 * 幂等按 information_schema 检查；
 * 回滚：ALTER TABLE user_setting DROP COLUMN learn_second_lang;
 *       ALTER TABLE user_setting DROP COLUMN summary_video_language_default;
 * 独立于已超 800 行的 SchemaMigration。
 */
@Component
@Profile("!portable")
@Order(3)
public class LanguageSettingsSchemaMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LanguageSettingsSchemaMigration.class);

    private final JdbcTemplate jdbc;

    public LanguageSettingsSchemaMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        addColumnIfMissing("learn_second_lang",
                "ALTER TABLE user_setting ADD COLUMN learn_second_lang VARCHAR(16) NULL "
                        + "COMMENT '第二语言：zh/en/ja/ko（NULL=en；仅用于总结/导图翻译）' AFTER summary_mode");
        addColumnIfMissing("summary_video_language_default",
                "ALTER TABLE user_setting ADD COLUMN summary_video_language_default TINYINT NULL "
                        + "COMMENT '总结/导图默认语言：NULL/0=第一语言（默认），1=视频语言' AFTER learn_second_lang");
    }

    private void addColumnIfMissing(String column, String ddl) {
        try {
            List<Object> found = jdbc.query(
                    "SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? "
                            + "AND COLUMN_NAME = ?",
                    (rs, i) -> 1, "user_setting", column);
            if (found.isEmpty()) {
                jdbc.execute(ddl);
                log.info("已补列: user_setting.{}", column);
            }
        } catch (Exception e) {
            log.warn("语言设置列检查/补齐失败（下次启动重试）: user_setting.{} -> {}", column, e.getMessage());
        }
    }
}