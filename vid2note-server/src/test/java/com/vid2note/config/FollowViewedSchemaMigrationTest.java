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

/** 订阅已查看列迁移幂等/容错单测（不连库）。 */
class FollowViewedSchemaMigrationTest {

    private JdbcTemplate jdbc;
    private FollowViewedSchemaMigration migration;

    @BeforeEach
    void setUp() {
        jdbc = Mockito.mock(JdbcTemplate.class);
        migration = new FollowViewedSchemaMigration(jdbc);
    }

    @Test
    void 缺列时两张表各补viewed_at() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString()))
                .thenReturn(List.of());
        migration.run(null);
        verify(jdbc, times(2)).query(ArgumentMatchers.contains("TABLE_SCHEMA = DATABASE()"),
                ArgumentMatchers.<RowMapper<Object>>any(), anyString());
        ArgumentCaptor<String> ddl = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).execute(ddl.capture());
        assertTrue(ddl.getAllValues().get(0).contains("subscription_video")
                && ddl.getAllValues().get(0).contains("ADD COLUMN viewed_at"), ddl.getAllValues().get(0));
        assertTrue(ddl.getAllValues().get(1).contains("collection_video")
                && ddl.getAllValues().get(1).contains("ADD COLUMN viewed_at"), ddl.getAllValues().get(1));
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
