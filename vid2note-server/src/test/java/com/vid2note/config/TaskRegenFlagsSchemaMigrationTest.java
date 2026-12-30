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

/** 重新生成选项列迁移幂等/容错单测（不连库）。 */
class TaskRegenFlagsSchemaMigrationTest {

    private JdbcTemplate jdbc;
    private TaskRegenFlagsSchemaMigration migration;

    @BeforeEach
    void setUp() {
        jdbc = Mockito.mock(JdbcTemplate.class);
        migration = new TaskRegenFlagsSchemaMigration(jdbc);
    }

    @Test
    void 缺列时补regen_flags() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString()))
                .thenReturn(List.of());
        migration.run(null);
        verify(jdbc, times(1)).query(ArgumentMatchers.contains("TABLE_SCHEMA = DATABASE()"),
                ArgumentMatchers.<RowMapper<Object>>any(), anyString());
        ArgumentCaptor<String> ddl = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(1)).execute(ddl.capture());
        assertTrue(ddl.getValue().contains("video_task")
                && ddl.getValue().contains("ADD COLUMN regen_flags")
                && ddl.getValue().contains("TEXT"), ddl.getValue());
    }

    @Test
    void 列已存在时不重建() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString()))
                .thenReturn(List.of(1));
        migration.run(null);
        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void 检查失败不抛出且下次可重试() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString()))
                .thenThrow(new RuntimeException("db down"));
        migration.run(null);
        verify(jdbc, never()).execute(anyString());
    }
}
