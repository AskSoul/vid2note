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

/** 任务来源列迁移幂等/回填/容错单测（不连库）。 */
class TaskOriginSchemaMigrationTest {

    private JdbcTemplate jdbc;
    private TaskOriginSchemaMigration migration;

    @BeforeEach
    void setUp() {
        jdbc = Mockito.mock(JdbcTemplate.class);
        migration = new TaskOriginSchemaMigration(jdbc);
    }

    @Test
    void 缺列时补列并按频道与合集关系回填一次() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any()))
                .thenReturn(List.of());
        when(jdbc.update(anyString(), anyString())).thenReturn(2, 1);
        // 补列后依次回填 channel / collection
        migration.run(null);
        verify(jdbc, times(1)).query(ArgumentMatchers.contains("TABLE_SCHEMA = DATABASE()"),
                ArgumentMatchers.<RowMapper<Object>>any());
        ArgumentCaptor<String> ddl = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(1)).execute(ddl.capture());
        assertTrue(ddl.getValue().contains("ADD COLUMN task_origin"), ddl.getValue());
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).update(sql.capture(), anyString());
        assertTrue(sql.getAllValues().get(0).contains("subscription_video"), sql.getAllValues().get(0));
        assertTrue(sql.getAllValues().get(1).contains("collection_video"), sql.getAllValues().get(1));
    }

    @Test
    void 列已存在时不回填不重建() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any()))
                .thenReturn(List.of(1));
        migration.run(null);
        verify(jdbc, never()).execute(anyString());
        verify(jdbc, never()).update(anyString(), anyString());
    }

    @Test
    void 检查失败不抛出且下次可重试() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any()))
                .thenThrow(new RuntimeException("db down"));
        migration.run(null);
        verify(jdbc, never()).execute(anyString());
    }
}
