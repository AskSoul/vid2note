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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 语言设置列迁移幂等/容错单测（不连库）。 */
class LanguageSettingsSchemaMigrationTest {

    private JdbcTemplate jdbc;
    private LanguageSettingsSchemaMigration migration;

    @BeforeEach
    void setUp() {
        jdbc = Mockito.mock(JdbcTemplate.class);
        migration = new LanguageSettingsSchemaMigration(jdbc);
    }

    @Test
    void 缺列时补两列() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString(), anyString()))
                .thenReturn(List.of());
        migration.run(null);
        verify(jdbc, times(2)).query(ArgumentMatchers.contains("TABLE_SCHEMA = DATABASE()"),
                ArgumentMatchers.<RowMapper<Object>>any(), anyString(), anyString());
        ArgumentCaptor<String> ddl = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).execute(ddl.capture());
        assertTrue(ddl.getAllValues().stream().anyMatch(s -> s.contains("ADD COLUMN learn_second_lang")), String.valueOf(ddl.getAllValues()));
        assertTrue(ddl.getAllValues().stream().anyMatch(s -> s.contains("ADD COLUMN summary_video_language_default")), String.valueOf(ddl.getAllValues()));
    }

    @Test
    void 列已存在时不重建() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString(), anyString()))
                .thenReturn(List.of(1));
        migration.run(null);
        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void 检查失败不抛出且下次可重试() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString(), anyString()))
                .thenThrow(new RuntimeException("db down"));
        migration.run(null);
        verify(jdbc, never()).execute(anyString());
    }
}