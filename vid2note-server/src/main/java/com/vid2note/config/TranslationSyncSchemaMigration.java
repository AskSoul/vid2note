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
 * 翻译同步设置字段存量库迁移（2026-12-29 #105，无 Flyway）：
 * user_setting 补 translation_auto_sync（NULL/0=关，默认；1=开，原文与译文同时修改时自动按最后修改侧同步）；
 * 幂等按 information_schema 检查；回滚：ALTER TABLE user_setting DROP COLUMN translation_auto_sync;
 */
@Component
@Profile("!portable")
@Order(3)
public class TranslationSyncSchemaMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(TranslationSyncSchemaMigration.class);

    private final JdbcTemplate jdbc;

    public TranslationSyncSchemaMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            List<Object> found = jdbc.query(
                    "SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? "
                            + "AND COLUMN_NAME = 'translation_auto_sync'",
                    (rs, i) -> 1, "user_setting");
            if (found.isEmpty()) {
                jdbc.execute("ALTER TABLE user_setting ADD COLUMN translation_auto_sync TINYINT NULL "
                        + "COMMENT '原文与译文同时修改自动按最后修改侧同步：NULL/0=关（默认），1=开' "
                        + "AFTER summary_video_language_default");
                log.info("已补列: user_setting.translation_auto_sync");
            }
        } catch (Exception e) {
            log.warn("翻译同步设置列检查/补齐失败（下次启动重试）: user_setting -> {}", e.getMessage());
        }
    }
}