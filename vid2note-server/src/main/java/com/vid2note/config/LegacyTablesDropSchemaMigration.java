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
 * #109 旧无引用表清理（MySQL 存量库，2026-12-29）：
 * DROP learn_dict_api_word（词典 API 已下线遗留表）/ user_bind（旧第三方账号绑定）/ redeem_code（旧兑换码）；
 * 新库由 schema.sql / deploy/mysql/init.sql 不再创建；幂等（IF EXISTS），每次启动执行亦安全。
 * 回滚：三表仅历史遗留且无业务代码引用；如需恢复请从清理前整库备份（.probe-tmp/db-backup-*.sql）导入，
 * 或按 git 历史版 schema.sql 重建 user_bind / redeem_code（learn_dict_api_word 为已下线词典 API 遗留，无需恢复）。
 */
@Component
@Profile("!portable")
@Order(3)
public class LegacyTablesDropSchemaMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LegacyTablesDropSchemaMigration.class);

    /** 固定表名白名单，避免动态拼接来源不可信 */
    static final List<String> LEGACY_TABLES = List.of("learn_dict_api_word", "redeem_code", "user_bind");

    private final JdbcTemplate jdbc;

    public LegacyTablesDropSchemaMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (String table : LEGACY_TABLES) {
            try {
                jdbc.execute("DROP TABLE IF EXISTS `" + table + "`");
            } catch (Exception e) {
                log.warn("旧表清理失败（下次启动重试）: {} -> {}", table, e.getMessage());
            }
        }
    }
}