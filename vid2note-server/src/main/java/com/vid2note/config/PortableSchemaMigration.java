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
import java.util.Map;

/**
 * 便携版 SQLite 存量库轻量迁移（2026-12-18）：SQLite 不支持 ADD COLUMN IF NOT EXISTS，
 * schema-sqlite.sql 的 CREATE TABLE IF NOT EXISTS 不会给已存在的表补新列。
 * 这里在启动时按 PRAGMA table_info 检查并 ALTER TABLE 补列（幂等）；新库由 schema-sqlite.sql 建全。
 */
@Component
@Profile("portable")
@Order(1)
public class PortableSchemaMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PortableSchemaMigration.class);

    private final JdbcTemplate jdbc;

    public PortableSchemaMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        addColumnIfMissing("user_setting", "ai_name",
                "ALTER TABLE user_setting ADD COLUMN ai_name TEXT NULL");
        addColumnIfMissing("user_setting", "ai_suggestions",
                "ALTER TABLE user_setting ADD COLUMN ai_suggestions TEXT NULL");
        // #93（2026-12-20）：单任务级「不要总结」
        addColumnIfMissing("video_task", "skip_summary",
                "ALTER TABLE video_task ADD COLUMN skip_summary INTEGER NOT NULL DEFAULT 0");
        // 2026-12-26：任务来源（仅在本次新补列时回填一次，避免重启把已复用为手动任务再次改写）
        if (addColumnIfMissing("video_task", "task_origin",
                "ALTER TABLE video_task ADD COLUMN task_origin TEXT NOT NULL DEFAULT 'manual'")) {
            backfillTaskOrigin();
        }
        // 2026-12-27：订阅新视频已查看时间（SQLite 存量库补列）
        addColumnIfMissing("subscription_video", "viewed_at",
                "ALTER TABLE subscription_video ADD COLUMN viewed_at DATETIME NULL");
        addColumnIfMissing("collection_video", "viewed_at",
                "ALTER TABLE collection_video ADD COLUMN viewed_at DATETIME NULL");
        // 2026-12-28：总结方式（SQLite 存量库补列）
        addColumnIfMissing("user_setting", "summary_mode",
                "ALTER TABLE user_setting ADD COLUMN summary_mode TEXT");
        // 2026-12-28：语言设置（第二语言 / 总结导图默认视频语言，SQLite 存量库补列）
        addColumnIfMissing("user_setting", "learn_second_lang",
                "ALTER TABLE user_setting ADD COLUMN learn_second_lang TEXT");
        addColumnIfMissing("user_setting", "summary_video_language_default",
                "ALTER TABLE user_setting ADD COLUMN summary_video_language_default INTEGER");
        addColumnIfMissing("user_setting", "translation_auto_sync",
                "ALTER TABLE user_setting ADD COLUMN translation_auto_sync INTEGER");
        // 2026-12-28：重新生成选项（SQLite 存量库补列）
        addColumnIfMissing("video_task", "regen_flags",
                "ALTER TABLE video_task ADD COLUMN regen_flags TEXT");
        // 2026-12-29 #109：旧无引用表幂等清理（新库 schema-sqlite.sql 已不建；旧库删除）
        jdbc.execute("DROP TABLE IF EXISTS learn_dict_api_word");
        jdbc.execute("DROP TABLE IF EXISTS redeem_code");
        jdbc.execute("DROP TABLE IF EXISTS user_bind");
        // 2026-12-29 #112：零引用旧列幂等清理（需 SQLite 3.35+ ALTER TABLE DROP COLUMN；sqlite-jdbc 3.46）
        dropLegacyColumns();
        // 2026-12-21 参考 Mika 供应商设置：供应商多模型 + 用途分配（SQLite 存量库补表并迁移）
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS user_provider_model ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "user_id INTEGER NOT NULL, "
                    + "provider_id INTEGER NOT NULL, "
                    + "kind TEXT NOT NULL, "
                    + "model TEXT, "
                    + "sort_order INTEGER NOT NULL DEFAULT 0, "
                    + "health_ok INTEGER, "
                    + "health_msg TEXT, "
                    + "health_checked_at DATETIME, "
                    + "health_retry_at DATETIME, "
                    + "created_at DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%S','now','localtime')), "
                    + "updated_at DATETIME)");
            // 2026-12-22 模型可用状态（A+C）：旧 SQLite 库补列
            addColumnIfMissing("user_provider_model", "health_ok",
                    "ALTER TABLE user_provider_model ADD COLUMN health_ok INTEGER NULL");
            addColumnIfMissing("user_provider_model", "health_msg",
                    "ALTER TABLE user_provider_model ADD COLUMN health_msg TEXT NULL");
            addColumnIfMissing("user_provider_model", "health_checked_at",
                    "ALTER TABLE user_provider_model ADD COLUMN health_checked_at DATETIME NULL");
            addColumnIfMissing("user_provider_model", "health_retry_at",
                    "ALTER TABLE user_provider_model ADD COLUMN health_retry_at DATETIME NULL");
            jdbc.execute("CREATE INDEX IF NOT EXISTS idx_pm_provider ON user_provider_model (provider_id)");
            jdbc.execute("CREATE INDEX IF NOT EXISTS idx_pm_user_kind ON user_provider_model (user_id, kind)");
            jdbc.execute("CREATE TABLE IF NOT EXISTS user_provider_role ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "user_id INTEGER NOT NULL, "
                    + "role TEXT NOT NULL, "
                    + "model_id INTEGER, "
                    + "updated_at DATETIME)");
            jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS uk_user_role ON user_provider_role (user_id, role)");
            migrateProvidersToMultiModel();
        } catch (Exception e) {
            log.warn("SQLite 供应商多模型表创建/迁移失败（下次启动重试）: {}", e.getMessage());
        }
    }

    /** 存量单模型供应商 → 供应商 + 模型 + 用途（SQLite 幂等迁移，口径同 MySQL SchemaMigration） */
    private void migrateProvidersToMultiModel() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, user_id, kind, preset, model, enabled FROM user_provider ORDER BY id");
        int migrated = 0;
        for (Map<String, Object> r : rows) {
            long pid = ((Number) r.get("id")).longValue();
            long uid = ((Number) r.get("user_id")).longValue();
            String kind = r.get("kind") == null ? null : String.valueOf(r.get("kind"));
            String preset = r.get("preset") == null ? null : String.valueOf(r.get("preset"));
            String model = r.get("model") == null ? null : String.valueOf(r.get("model"));
            int enabled = r.get("enabled") == null ? 0 : ((Number) r.get("enabled")).intValue();
            String modelKind = "asr".equals(kind) ? "asr" : "llm";
            Integer existing = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM user_provider_model WHERE provider_id = ?", Integer.class, pid);
            Long modelId;
            if (existing == null || existing == 0) {
                String m = model;
                if (preset != null && "local".equalsIgnoreCase(preset)) m = "FunASR";
                else if (preset != null && "volcano".equalsIgnoreCase(preset) && (m == null || m.isBlank())) m = "豆包语音识别";
                jdbc.update("INSERT INTO user_provider_model (user_id, provider_id, kind, model, sort_order) "
                                + "VALUES (?, ?, ?, ?, 0)",
                        uid, pid, modelKind, (m == null || m.isBlank()) ? null : m.trim());
                modelId = jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
                migrated++;
            } else {
                List<Long> ids = jdbc.query(
                        "SELECT id FROM user_provider_model WHERE provider_id = ? ORDER BY sort_order, id LIMIT 1",
                        (rs, i) -> rs.getLong(1), pid);
                modelId = ids.isEmpty() ? null : ids.get(0);
            }
            if ("chat".equals(kind)) {
                jdbc.update("UPDATE user_provider SET kind = 'llm' WHERE id = ?", pid);
            }
            if (enabled == 1 && modelId != null) {
                String role = "chat".equals(kind) ? "chat" : ("asr".equals(kind) ? "asr" : "llm");
                upsertProviderRole(uid, role, modelId);
            }
        }
        if (migrated > 0) {
            log.info("SQLite 存量供应商已迁移为多模型结构: {} 个模型", migrated);
        }
    }

    private void upsertProviderRole(long userId, String role, Long modelId) {
        List<Long> ids = jdbc.query(
                "SELECT id FROM user_provider_role WHERE user_id = ? AND role = ?",
                (rs, i) -> rs.getLong(1), userId, role);
        if (ids.isEmpty()) {
            jdbc.update("INSERT INTO user_provider_role (user_id, role, model_id) VALUES (?, ?, ?)",
                    userId, role, modelId);
        } else {
            jdbc.update("UPDATE user_provider_role SET model_id = ?, updated_at = datetime('now','localtime') WHERE id = ?",
                    modelId, ids.get(0));
        }
    }

    private boolean addColumnIfMissing(String table, String column, String ddl) {
        try {
            List<Map<String, Object>> cols = jdbc.queryForList("PRAGMA table_info(" + table + ")");
            boolean exists = cols.stream()
                    .anyMatch(m -> column.equalsIgnoreCase(String.valueOf(m.get("name"))));
            if (!exists) {
                jdbc.execute(ddl);
                log.info("SQLite 已补齐列: {}.{}", table, column);
                return true;
            }
        } catch (Exception e) {
            log.warn("SQLite 列检查/补齐失败（下次启动重试）: {}.{} -> {}", table, column, e.getMessage());
        }
        return false;
    }

    /** #112 零引用旧列清理（幂等；固定白名单，SQLite 3.35+ 支持 DROP COLUMN） */
    private void dropLegacyColumns() {
        for (String[] pair : new String[][]{
                {"user", "password_hash"}, {"user", "tier"},
                {"user_setting", "summary_content_tpl"}, {"user_setting", "quote_config"},
                {"user_setting", "summary_reading_tpl"}, {"user_setting", "summary_glance_tpl"},
                {"user_setting", "dict_api_enabled"}, {"user_setting", "dict_api_platform"},
                {"user_setting", "dict_api_key"}, {"user_setting", "dict_api_secret_enc"}}) {
            dropColumnIfExists(pair[0], pair[1]);
        }
    }

    private void dropColumnIfExists(String table, String column) {
        try {
            List<Map<String, Object>> cols = jdbc.queryForList("PRAGMA table_info(" + table + ")");
            boolean exists = cols.stream()
                    .anyMatch(m -> column.equalsIgnoreCase(String.valueOf(m.get("name"))));
            if (!exists) {
                return;
            }
            jdbc.execute("ALTER TABLE \"" + table + "\" DROP COLUMN " + column);
            log.info("SQLite 已删除旧列: {}.{}", table, column);
        } catch (Exception e) {
            log.warn("SQLite 旧列删除失败（下次启动重试）: {}.{} -> {}", table, column, e.getMessage());
        }
    }

    /** 存量任务来源回填（口径同 MySQL TaskOriginSchemaMigration；表缺失时忽略） */
    private void backfillTaskOrigin() {
        for (String[] pair : new String[][]{{"channel", "subscription_video"}, {"collection", "collection_video"}}) {
            try {
                int n = jdbc.update("UPDATE video_task SET task_origin = ? WHERE task_origin = 'manual' "
                        + "AND id IN (SELECT DISTINCT task_id FROM " + pair[1] + " WHERE task_id IS NOT NULL)",
                        pair[0]);
                if (n > 0) log.info("SQLite 任务来源回填 {}: {} 条", pair[0], n);
            } catch (Exception e) {
                log.warn("SQLite 任务来源回填失败（{} <- {}）: {}", pair[0], pair[1], e.getMessage());
            }
        }
    }
}
