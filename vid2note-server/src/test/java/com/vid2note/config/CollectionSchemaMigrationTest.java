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

class CollectionSchemaMigrationTest {
    private JdbcTemplate jdbc;
    private CollectionSchemaMigration migration;

    @BeforeEach
    void setUp() {
        jdbc = Mockito.mock(JdbcTemplate.class);
        migration = new CollectionSchemaMigration(jdbc);
    }

    @Test
    void createsTablesUsingCurrentDatabase() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString()))
                .thenReturn(List.of());
        migration.run(null);
        verify(jdbc, times(2)).query(ArgumentMatchers.contains("TABLE_SCHEMA = DATABASE()"),
                ArgumentMatchers.<RowMapper<Object>>any(), anyString());
        ArgumentCaptor<String> ddl = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).execute(ddl.capture());
        assertTrue(ddl.getAllValues().get(0).contains("collection_subscription"));
        assertTrue(ddl.getAllValues().get(1).contains("collection_video"));
    }

    @Test
    void skipsExistingTablesAndSwallowsFailure() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString()))
                .thenReturn(List.of(1));
        migration.run(null);
        verify(jdbc, never()).execute(anyString());

        Mockito.reset(jdbc);
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(), anyString()))
                .thenThrow(new RuntimeException("db down"));
        migration.run(null);
        verify(jdbc, never()).execute(anyString());
    }
}