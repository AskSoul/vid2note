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
 * #112 零引用旧列清理（MySQL 存量库，2026-12-29）：
 * 删除 user.password_hash / user.tier 与 user_setting 的 summary_content_tpl、quote_config、
 * summary_reading_tpl、summary_glance_tpl、dict_api_enabled、dict_api_platform、dict_api_key、dict_api_secret_enc。
 * 新库由 schema.sql / deploy/mysql/init.sql 不再创建（schema-sqlite.sql 同步）；幂等：information_schema 存在才 DROP COLUMN。
 * 保留列（被 API/运行代码/迁移回填引用）：user.account_id/role/expires_at/must_change_password、
 * user_setting.llm_* 与 asr_*（SchemaMigration.migrateLegacyProviders 回填）、dict_provider/youdao/baidu（查词来源在用）。
 * 回滚：从清理前整库备份 .probe-tmp/db-backup-cols-*.sql（归档 _archive/vid2note-db-backup-2026-12-29-cols）恢复，
 * 或按 git 历史版 schema.sql 重新加列（旧数据已备份，可丢弃）。
 */
@Component
@Profile("!portable")
@Order(3)
public class LegacyColumnsDropSchemaMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LegacyColumnsDropSchemaMigration.class);

    public record Column(String table, String column) {
    }

    /** 固定表/列白名单，避免动态拼接来源不可信 */
    static final List<Column> LEGACY_COLUMNS = List.of(
            new Column("user", "password_hash"),
            new Column("user", "tier"),
            new Column("user_setting", "summary_content_tpl"),
            new Column("user_setting", "quote_config"),
            new Column("user_setting", "summary_reading_tpl"),
            new Column("user_setting", "summary_glance_tpl"),
            new Column("user_setting", "dict_api_enabled"),
            new Column("user_setting", "dict_api_platform"),
            new Column("user_setting", "dict_api_key"),
            new Column("user_setting", "dict_api_secret_enc"));

    private final JdbcTemplate jdbc;

    public LegacyColumnsDropSchemaMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (Column c : LEGACY_COLUMNS) {
            dropIfExists(c);
        }
    }

    private void dropIfExists(Column c) {
        try {
            List<Object> found = jdbc.query(
                    "SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = ? AND COLUMN_NAME = ?",
                    (rs, i) -> 1, c.table(), c.column());
            if (found.isEmpty()) {
                return;
            }
            jdbc.execute("ALTER TABLE `" + c.table() + "` DROP COLUMN `" + c.column() + "`");
            log.info("已删除旧列: {}.{}", c.table(), c.column());
        } catch (Exception e) {
            log.warn("旧列清理失败（下次启动重试）: {}.{} -> {}", c.table(), c.column(), e.getMessage());
        }
    }
}