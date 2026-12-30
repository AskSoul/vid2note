package com.vid2note.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #112 零引用旧列 DROP 迁移幂等/容错单测（不连库）。 */
class LegacyColumnsDropSchemaMigrationTest {

    private JdbcTemplate jdbc;
    private LegacyColumnsDropSchemaMigration migration;

    @BeforeEach
    void setUp() {
        jdbc = Mockito.mock(JdbcTemplate.class);
        migration = new LegacyColumnsDropSchemaMigration(jdbc);
    }

    @Test
    void 列存在时删除十列且已不存在时跳过() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString(), anyString()))
                .thenReturn(List.of(1));
        migration.run(null);
        migration.run(null);
        ArgumentCaptor<String> ddl = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(20)).execute(ddl.capture());
        assertTrue(ddl.getAllValues().get(0).contains("ALTER TABLE `user` DROP COLUMN `password_hash`"));
        assertTrue(ddl.getAllValues().get(1).contains("ALTER TABLE `user` DROP COLUMN `tier`"));
        assertTrue(ddl.getAllValues().get(9).contains("ALTER TABLE `user_setting` DROP COLUMN `dict_api_secret_enc`"));

        Mockito.reset(jdbc);
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString(), anyString()))
                .thenReturn(List.of());
        migration.run(null);
        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void 单列失败不阻断其余列且不抛出() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString(), anyString()))
                .thenReturn(List.of(1));
        doThrow(new RuntimeException("drop failed")).when(jdbc).execute(ArgumentMatchers.contains("`quote_config`"));
        migration.run(null);
        ArgumentCaptor<String> ddl = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(10)).execute(ddl.capture());
        assertTrue(ddl.getAllValues().stream().anyMatch(s -> s.contains("`dict_api_secret_enc`")));
    }

    @Test
    void 检查失败不抛出且下次可重试() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString(), anyString()))
                .thenThrow(new RuntimeException("db down"));
        migration.run(null);
        verify(jdbc, never()).execute(anyString());
    }
}