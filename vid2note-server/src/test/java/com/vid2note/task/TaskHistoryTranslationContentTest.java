package com.vid2note.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.file.FileStorageService;
import com.vid2note.pipeline.PipelineExecutor;
import com.vid2note.task.dto.HistoryContentVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.when;

/** 历史版本译文快照读取（#105）：summary_trans_* 按 Markdown 文本、map_trans_* 按导图树只读返回。 */
class TaskHistoryTranslationContentTest {

    private static final LoginUser USER = new LoginUser(1L, "admin@vid2note.local", "ADMIN");

    @TempDir
    Path dir;

    @Test
    @SuppressWarnings("unchecked")
    void readsTranslationHistoryAsTextAndMapTree() throws Exception {
        VideoTaskMapper taskMapper = Mockito.mock(VideoTaskMapper.class);
        TaskArtifactMapper artifactMapper = Mockito.mock(TaskArtifactMapper.class);
        TaskArtifactHistoryMapper historyMapper = Mockito.mock(TaskArtifactHistoryMapper.class);
        ObjectMapper om = new ObjectMapper();
        ObjectProvider<PipelineExecutor> provider = Mockito.mock(ObjectProvider.class);
        ThreadPoolTaskExecutor pool = Mockito.mock(ThreadPoolTaskExecutor.class);
        TaskHistoryService svc = new TaskHistoryService(taskMapper, artifactMapper, historyMapper,
                Mockito.mock(FileStorageService.class), om, provider, pool);

        VideoTask task = new VideoTask();
        task.setId(10L);
        task.setUserId(1L);
        task.setStatus(TaskStatus.DONE);
        when(taskMapper.selectById(10L)).thenReturn(task);

        Path md = dir.resolve("summary-trans-en.md");
        Files.writeString(md, "## Summary\n\nReadonly translation");
        TaskArtifactHistory hs = history(11L, "summary_trans_en", md);
        when(historyMapper.selectById(11L)).thenReturn(hs);
        HistoryContentVO textVo = svc.historyContent(USER, 10L, 11L);
        assertEquals("summary_trans_en", textVo.type());
        assertEquals("## Summary\n\nReadonly translation", textVo.text());
        assertNull(textVo.mapTree());

        Path map = dir.resolve("map-trans-en.json");
        Files.writeString(map, "{\"content\":\"Root\",\"children\":[{\"content\":\"Branch\",\"t\":12}]}");
        TaskArtifactHistory hm = history(12L, "map_trans_ja", map);
        when(historyMapper.selectById(12L)).thenReturn(hm);
        HistoryContentVO mapVo = svc.historyContent(USER, 10L, 12L);
        assertEquals("map_trans_ja", mapVo.type());
        assertNull(mapVo.text());
        assertNotNull(mapVo.mapTree());
        assertEquals("Root", om.valueToTree(mapVo.mapTree()).path("content").asText());
    }

    private static TaskArtifactHistory history(long id, String type, Path path) {
        TaskArtifactHistory h = new TaskArtifactHistory();
        h.setId(id);
        h.setTaskId(10L);
        h.setType(type);
        h.setPath(path.toString());
        h.setSize(1L);
        return h;
    }
}