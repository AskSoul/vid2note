package com.vid2note.config;

import com.vid2note.common.crypto.SecretCrypto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** SchemaMigration 关键迁移幂等/容错单测（不连库，桩 JdbcTemplate；库名用 DATABASE() 跟随当前连接）。 */
class SchemaMigrationTest {

    private JdbcTemplate jdbc;
    private SchemaMigration migration;

    @BeforeEach
    void setUp() {
        jdbc = Mockito.mock(JdbcTemplate.class);
        migration = new SchemaMigration(jdbc, Mockito.mock(SecretCrypto.class));
    }

    @Test
    void migrateOldTemplateRefsIsIdempotentAndSwallowsDbFailure() {
        when(jdbc.update(anyString())).thenReturn(1, 0);
        ReflectionTestUtils.invokeMethod(migration, "migrateOldTemplateRefs");
        ReflectionTestUtils.invokeMethod(migration, "migrateOldTemplateRefs");
        verify(jdbc, times(2)).update("UPDATE video_task SET template_id = NULL WHERE template_id IN (-2, -3)");

        Mockito.reset(jdbc);
        when(jdbc.update(anyString())).thenThrow(new RuntimeException("db down"));
        assertDoesNotThrow(() -> ReflectionTestUtils.invokeMethod(migration, "migrateOldTemplateRefs"));
    }

    @Test
    void addColumnIfMissingOnlyExecutesWhenColumnMissingAndUsesDatabase() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(),
                anyString(), anyString()))
                .thenReturn(List.of(), List.of(1));
        String ddl = "ALTER TABLE video_task ADD COLUMN demo_col INT NULL";
        ReflectionTestUtils.invokeMethod(migration, "addColumnIfMissing",
                "video_task", "demo_col", ddl);
        ReflectionTestUtils.invokeMethod(migration, "addColumnIfMissing",
                "video_task", "demo_col", ddl);
        verify(jdbc, times(1)).execute(ddl);
        verify(jdbc, never()).execute(Mockito.contains("DROP"));
        verify(jdbc, times(2)).query(ArgumentMatchers.contains("TABLE_SCHEMA = DATABASE()"),
                ArgumentMatchers.<RowMapper<Object>>any(),
                ArgumentMatchers.eq("video_task"), ArgumentMatchers.eq("demo_col"));
    }

    @Test
    void modifyColumnIfTypeOnlyExecutesForLegacyTypeAndUsesDatabase() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<String>>any(),
                anyString(), anyString()))
                .thenReturn(List.of("int"), List.of("decimal"), List.of("decimal"));
        String ddl = "ALTER TABLE video_task MODIFY COLUMN demo_col DECIMAL(4,1) NULL";
        ReflectionTestUtils.invokeMethod(migration, "modifyColumnIfType",
                "video_task", "demo_col", "int", ddl);
        ReflectionTestUtils.invokeMethod(migration, "modifyColumnIfType",
                "video_task", "demo_col", "int", ddl);
        verify(jdbc, times(1)).execute(ddl);
        verify(jdbc, times(2)).query(ArgumentMatchers.contains("TABLE_SCHEMA = DATABASE()"),
                ArgumentMatchers.<RowMapper<String>>any(),
                ArgumentMatchers.eq("video_task"), ArgumentMatchers.eq("demo_col"));
    }

    @Test
    void createTableIfMissingSwallowsCheckErrorsAndUsesDatabase() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(),
                anyString())).thenThrow(new RuntimeException("no db"));
        assertDoesNotThrow(() -> ReflectionTestUtils.invokeMethod(migration, "createTableIfMissing",
                "tmp_table", "CREATE TABLE tmp_table (id BIGINT)"));
        verify(jdbc, never()).execute(anyString());
        verify(jdbc).query(ArgumentMatchers.contains("TABLE_SCHEMA = DATABASE()"),
                ArgumentMatchers.<RowMapper<Object>>any(), ArgumentMatchers.eq("tmp_table"));
    }

    @Test
    void literalSchemaQueriesUseDatabaseFunction() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<String>>any()))
                .thenReturn(List.of("YES"));
        ReflectionTestUtils.invokeMethod(migration, "nullifyEmailColumn");
        verify(jdbc).query(ArgumentMatchers.contains("TABLE_SCHEMA = DATABASE()"),
                ArgumentMatchers.<RowMapper<String>>any());

        Mockito.reset(jdbc);
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<Object>>any()))
                .thenReturn(List.of(1));
        ReflectionTestUtils.invokeMethod(migration, "migrateWordUniqueKey");
        verify(jdbc).query(ArgumentMatchers.contains("TABLE_SCHEMA = DATABASE()"),
                ArgumentMatchers.<RowMapper<Object>>any());
    }
}