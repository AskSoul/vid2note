package com.vid2note.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 翻译同步开关列迁移幂等/容错单测（不连库）。 */
class TranslationSyncSchemaMigrationTest {

    private JdbcTemplate jdbc;
    private TranslationSyncSchemaMigration migration;

    @BeforeEach
    void setUp() {
        jdbc = Mockito.mock(JdbcTemplate.class);
        migration = new TranslationSyncSchemaMigration(jdbc);
    }

    @Test
    void 缺列时补translation_auto_sync() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString()))
                .thenReturn(List.of());
        migration.run(null);
        verify(jdbc, times(1)).execute(ArgumentMatchers.contains("translation_auto_sync"));
    }

    @Test
    void 列已存在时不重建且异常不抛出() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString()))
                .thenReturn(List.of(1));
        migration.run(null);
        verify(jdbc, never()).execute(anyString());
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString()))
                .thenThrow(new RuntimeException("db down"));
        migration.run(null);
        verify(jdbc, never()).execute(anyString());
    }
}