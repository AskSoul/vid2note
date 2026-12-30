package com.vid2note.task;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.file.FileStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** TaskNoteService 单测（2026-12-25 M3.3 补齐）：随手笔记读写/空内容删除/归属校验/聚合时间 */
class TaskNoteServiceTest {

    private static final LoginUser USER = new LoginUser(1L, "admin@vid2note.local", "ADMIN");

    @TempDir
    Path tmp;

    private VideoTaskMapper taskMapper;
    private TaskArtifactMapper artifactMapper;
    private FileStorageService storage;
    private TaskNoteService service;

    @BeforeEach
    void setUp() {
        MybatisTestSupport.init();
        taskMapper = Mockito.mock(VideoTaskMapper.class);
        artifactMapper = Mockito.mock(TaskArtifactMapper.class);
        storage = Mockito.mock(FileStorageService.class);
        service = new TaskNoteService(taskMapper, artifactMapper, storage);
    }

    private void stubTask(long id, long userId, String status) {
        VideoTask t = new VideoTask();
        t.setId(id);
        t.setUserId(userId);
        t.setStatus(status);
        when(taskMapper.selectById(id)).thenReturn(t);
    }

    private TaskArtifact artifact(long taskId, String path, LocalDateTime at) {
        TaskArtifact a = new TaskArtifact();
        a.setTaskId(taskId);
        a.setType(TaskArtifact.QUICK_NOTE);
        a.setPath(path);
        a.setCreatedAt(at);
        return a;
    }

    @Test
    void quickNoteReadsExistingFileOrReturnsEmpty() throws Exception {
        stubTask(10L, 1L, TaskStatus.DONE);
        when(artifactMapper.selectOne(any())).thenReturn(null);
        assertEquals("", service.quickNote(USER, 10L));

        Path file = tmp.resolve("quick-note.md");
        Files.writeString(file, "我的随手笔记");
        when(artifactMapper.selectOne(any())).thenReturn(artifact(10L, file.toString(), LocalDateTime.now()));
        assertEquals("我的随手笔记", service.quickNote(USER, 10L));

        when(artifactMapper.selectOne(any())).thenReturn(artifact(10L, tmp.resolve("missing.md").toString(), LocalDateTime.now()));
        assertEquals("", service.quickNote(USER, 10L));
    }

    @Test
    void saveQuickNoteBlankDeletesFileAndArtifact() throws Exception {
        stubTask(10L, 1L, TaskStatus.DONE);
        Path file = tmp.resolve("quick-note.md");
        Files.writeString(file, "旧内容");
        when(artifactMapper.selectOne(any())).thenReturn(artifact(10L, file.toString(), LocalDateTime.now()));

        String out = service.saveQuickNote(USER, 10L, "   ");
        assertEquals("", out);
        assertFalse(Files.exists(file));
        verify(artifactMapper).delete(any());
    }

    @Test
    void saveQuickNoteCreatesFileAndArtifactWhenNew() throws Exception {
        stubTask(10L, 1L, TaskStatus.DONE);
        when(storage.taskDir(1L, 10L)).thenReturn(tmp);
        when(artifactMapper.selectOne(any())).thenReturn(null);

        String out = service.saveQuickNote(USER, 10L, "新随手笔记");
        assertEquals("新随手笔记", out);
        Path file = tmp.resolve("quick-note.md");
        assertTrue(Files.exists(file));
        assertEquals("新随手笔记", Files.readString(file));
        ArgumentCaptor<TaskArtifact> cap = ArgumentCaptor.forClass(TaskArtifact.class);
        verify(artifactMapper).insert(cap.capture());
        assertEquals(10L, cap.getValue().getTaskId());
        assertEquals(TaskArtifact.QUICK_NOTE, cap.getValue().getType());
        assertEquals(file.toString(), cap.getValue().getPath());
    }

    @Test
    void saveQuickNoteUpdatesExistingFileAndTimestamp() throws Exception {
        stubTask(10L, 1L, TaskStatus.DONE);
        when(storage.taskDir(1L, 10L)).thenReturn(tmp);
        Path file = tmp.resolve("quick-note.md");
        Files.writeString(file, "旧内容");
        TaskArtifact old = artifact(10L, file.toString(), LocalDateTime.now().minusDays(1));
        when(artifactMapper.selectOne(any())).thenReturn(old);

        service.saveQuickNote(USER, 10L, "更新内容");
        assertEquals("更新内容", Files.readString(file));
        verify(artifactMapper, never()).insert(any(TaskArtifact.class));
        verify(artifactMapper).updateById(old);
        assertEquals(TaskArtifact.QUICK_NOTE, old.getType());
    }

    @Test
    void saveQuickNoteRejectsTooLongAndOwnershipErrors() {
        stubTask(10L, 1L, TaskStatus.DONE);
        BizException tooLong = assertThrows(BizException.class,
                () -> service.saveQuickNote(USER, 10L, "x".repeat(200_001)));
        assertTrue(tooLong.getMessage().contains("长度上限"));

        when(taskMapper.selectById(99L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.quickNote(USER, 99L));
        assertTrue(missing.getMessage().contains("任务不存在"));

        stubTask(11L, 1L, TaskStatus.DELETED);
        BizException deleted = assertThrows(BizException.class, () -> service.quickNote(USER, 11L));
        assertTrue(deleted.getMessage().contains("任务不存在"));

        stubTask(12L, 2L, TaskStatus.DONE);
        BizException forbidden = assertThrows(BizException.class, () -> service.quickNote(USER, 12L));
        assertTrue(forbidden.getMessage().contains("无权访问该任务"));
    }

    @Test
    void quickNoteStateReturnsContentAndStableRevision() throws Exception {
        stubTask(10L, 1L, TaskStatus.DONE);
        when(artifactMapper.selectOne(any())).thenReturn(null);
        var empty = service.quickNoteState(USER, 10L);
        assertEquals("", empty.content());
        assertEquals(ContentRevision.of(""), empty.revision());

        Path file = tmp.resolve("quick-note.md");
        Files.writeString(file, "内容");
        when(artifactMapper.selectOne(any())).thenReturn(artifact(10L, file.toString(), LocalDateTime.now()));
        var state = service.quickNoteState(USER, 10L);
        assertEquals("内容", state.content());
        assertEquals(ContentRevision.of("内容"), state.revision());
    }

    @Test
    void saveQuickNoteAutoChecksRevisionAndUpdates() throws Exception {
        stubTask(10L, 1L, TaskStatus.DONE);
        when(storage.taskDir(1L, 10L)).thenReturn(tmp);
        Path file = tmp.resolve("quick-note.md");
        Files.writeString(file, "旧内容");
        TaskArtifact old = artifact(10L, file.toString(), LocalDateTime.now().minusDays(1));
        when(artifactMapper.selectOne(any())).thenReturn(old);

        var saved = service.saveQuickNoteAuto(USER, 10L, "新内容", ContentRevision.of("旧内容"), false);
        assertEquals("新内容", saved.content());
        assertEquals(ContentRevision.of("新内容"), saved.revision());
        assertEquals("新内容", Files.readString(file));
        verify(artifactMapper).updateById(old);

        BizException conflict = assertThrows(BizException.class,
                () -> service.saveQuickNoteAuto(USER, 10L, "覆盖", "stale", false));
        assertEquals(40901, conflict.getCode());
        assertEquals("新内容", Files.readString(file));
    }

    @Test
    void saveQuickNoteAutoBlankKeepsArtifactUntilExplicitClear() throws Exception {
        stubTask(10L, 1L, TaskStatus.DONE);
        when(storage.taskDir(1L, 10L)).thenReturn(tmp);
        Path file = tmp.resolve("quick-note.md");
        Files.writeString(file, "旧内容");
        TaskArtifact old = artifact(10L, file.toString(), LocalDateTime.now().minusDays(1));
        when(artifactMapper.selectOne(any())).thenReturn(old);

        var blank = service.saveQuickNoteAuto(USER, 10L, "", ContentRevision.of("旧内容"), false);
        assertEquals("", blank.content());
        assertTrue(Files.exists(file));
        assertEquals("", Files.readString(file));
        verify(artifactMapper, never()).delete(any());

        var cleared = service.saveQuickNoteAuto(USER, 10L, "", blank.revision(), true);
        assertEquals("", cleared.content());
        assertFalse(Files.exists(file));
        verify(artifactMapper).delete(any());
    }

    @Test
    void saveQuickNoteAutoBlankWithoutArtifactCreatesNothing() throws Exception {
        stubTask(10L, 1L, TaskStatus.DONE);
        when(storage.taskDir(1L, 10L)).thenReturn(tmp);
        when(artifactMapper.selectOne(any())).thenReturn(null);
        var out = service.saveQuickNoteAuto(USER, 10L, "   ", ContentRevision.of(""), false);
        assertEquals("", out.content());
        assertFalse(Files.exists(tmp.resolve("quick-note.md")));
        verify(artifactMapper, never()).insert(any(TaskArtifact.class));
    }

    @Test
    void quickNoteTimesOnlyReturnsExistingNonEmptyFiles() throws Exception {
        VideoTask t1 = new VideoTask();
        t1.setId(10L);
        t1.setUserId(1L);
        t1.setStatus(TaskStatus.DONE);
        VideoTask t2 = new VideoTask();
        t2.setId(11L);
        t2.setUserId(1L);
        t2.setStatus(TaskStatus.DONE);
        when(taskMapper.selectList(any())).thenReturn(List.of(t1, t2));
        Path f10 = tmp.resolve("10.md");
        Files.writeString(f10, "有内容");
        Path f11 = tmp.resolve("11.md");
        Files.writeString(f11, "");
        LocalDateTime at = LocalDateTime.of(2026, 12, 25, 10, 0);
        TaskArtifact a10 = artifact(10L, f10.toString(), at);
        TaskArtifact a11 = artifact(11L, f11.toString(), at);
        TaskArtifact a12 = artifact(12L, tmp.resolve("missing.md").toString(), at);
        when(artifactMapper.selectList(any())).thenReturn(List.of(a10, a11, a12));

        Map<Long, LocalDateTime> times = service.quickNoteTimes(1L);
        assertEquals(1, times.size());
        assertEquals(at, times.get(10L));
        assertFalse(times.containsKey(11L));
        assertFalse(times.containsKey(12L));
    }

    @Test
    void quickNoteTimesReturnsEmptyWhenNoTasks() {
        when(taskMapper.selectList(any())).thenReturn(List.of());
        assertEquals(Map.of(), service.quickNoteTimes(1L));
        verify(artifactMapper, never()).selectList(any());
        verify(artifactMapper, never()).selectById(anyLong());
    }
}
