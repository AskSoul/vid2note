package com.vid2note.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** #109 旧无引用表 DROP 迁移幂等/容错单测（不连库）。 */
class LegacyTablesDropSchemaMigrationTest {

    private JdbcTemplate jdbc;
    private LegacyTablesDropSchemaMigration migration;

    @BeforeEach
    void setUp() {
        jdbc = Mockito.mock(JdbcTemplate.class);
        migration = new LegacyTablesDropSchemaMigration(jdbc);
    }

    @Test
    void 启动幂等清理三张旧表() {
        migration.run(null);
        migration.run(null);
        verify(jdbc, times(2)).execute(contains("DROP TABLE IF EXISTS `learn_dict_api_word`"));
        verify(jdbc, times(2)).execute(contains("DROP TABLE IF EXISTS `redeem_code`"));
        verify(jdbc, times(2)).execute(contains("DROP TABLE IF EXISTS `user_bind`"));
    }

    @Test
    void 单表失败不阻断其余表且不抛出() {
        doThrow(new RuntimeException("db down")).when(jdbc).execute(contains("redeem_code"));
        migration.run(null);
        verify(jdbc, times(3)).execute(anyString());
        verify(jdbc).execute(contains("DROP TABLE IF EXISTS `learn_dict_api_word`"));
        verify(jdbc).execute(contains("DROP TABLE IF EXISTS `redeem_code`"));
        verify(jdbc).execute(contains("DROP TABLE IF EXISTS `user_bind`"));
    }
}