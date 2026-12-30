package com.vid2note.pipeline;

import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.config.AppProperties;
import com.vid2note.drive.DriveService;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskService;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** DownloadStep.run（5.3）：抖音路径正常下载落盘；依赖抛错与产物缺失两条失败路径。 */
class DownloadStepTest {

    @TempDir
    Path tempDir;

    private static final String SOURCE_URL = "https://v.douyin.com/abc/";

    private static TaskContext ctx(VideoTask task, TaskContext.Ops ops) {
        return new TaskContext(task, null, null, Map.of(), null, ops, new AtomicBoolean(false),
                false, false, false, null);
    }

    private static VideoTask task(long id, Path dir) {
        VideoTask task = new VideoTask();
        task.setId(id);
        task.setUserId(1L);
        task.setPlatform(Platforms.DOUYIN);
        task.setSourceUrl(SOURCE_URL);
        task.setFileDir(dir.toString());
        return task;
    }

    private static DownloadStep step(YtDlpClient ytDlp, DouyinClient douyin, TaskService taskService) {
        return new DownloadStep(ytDlp, douyin, Mockito.mock(BilibiliClient.class),
                Mockito.mock(AppProperties.class),
                Mockito.mock(DriveService.class), taskService);
    }

    @Test
    void douyinDownloadsSourceAndRegistersArtifact() throws Exception {
        TaskContext.Ops ops = Mockito.mock(TaskContext.Ops.class);
        DouyinClient douyin = Mockito.mock(DouyinClient.class);
        when(douyin.resolve(SOURCE_URL)).thenReturn(new DouyinClient.DouyinInfo(
                "抖音标题", 12.0, "cover.jpg", "https://cdn/v.mp4", List.of(), "作者", "aid", 1700000000L, "desc"));
        YtDlpClient ytDlp = Mockito.mock(YtDlpClient.class);
        doAnswer(inv -> {
            Files.writeString(tempDir.resolve("source.mp4"), "video");
            return null;
        }).when(ytDlp).downloadAudio(eq("https://cdn/v.mp4"), eq(tempDir), any(), any(), any(), isNull());
        TaskService taskService = Mockito.mock(TaskService.class);

        step(ytDlp, douyin, taskService).run(ctx(task(41L, tempDir), ops));

        Path source = tempDir.resolve("source.mp4");
        verify(ops).status(TaskStatus.DOWNLOADING, 2, "解析链接…");
        verify(ops).updateMeta("抖音标题", "cover.jpg", 12.0);
        verify(ops).status(TaskStatus.DOWNLOADING, 5, "下载视频流…");
        verify(ops).addArtifact(TaskArtifact.SOURCE, source.toString());
        verify(ops).status(TaskStatus.DOWNLOADING, 55, "下载完成");
        verify(taskService, never()).scheduleLocalCover(any(Long.class));
    }

    @Test
    void resolveFailureWrapsBizExceptionAndSkipsDownload() {
        TaskContext.Ops ops = Mockito.mock(TaskContext.Ops.class);
        DouyinClient douyin = Mockito.mock(DouyinClient.class);
        when(douyin.resolve(SOURCE_URL)).thenThrow(new BizException("风控拦截"));
        YtDlpClient ytDlp = Mockito.mock(YtDlpClient.class);
        DownloadStep step = step(ytDlp, douyin, Mockito.mock(TaskService.class));

        BizException e = assertThrows(BizException.class, () -> step.run(ctx(task(42L, tempDir), ops)));

        assertTrue(e.getMessage().contains("抖音解析失败：风控拦截"), e.getMessage());
        assertTrue(e.getMessage().contains("上传视频"), e.getMessage());
        verify(ytDlp, never()).downloadAudio(anyString(), any(), any(), any(), any(), any());
        verify(ops, never()).addArtifact(anyString(), anyString());
    }

    @Test
    void missingOutputFileFailsAfterDownload() {
        TaskContext.Ops ops = Mockito.mock(TaskContext.Ops.class);
        DouyinClient douyin = Mockito.mock(DouyinClient.class);
        when(douyin.resolve(SOURCE_URL)).thenReturn(new DouyinClient.DouyinInfo(
                null, null, null, "https://cdn/v.mp4", List.of(), null, null, null, null));
        YtDlpClient ytDlp = Mockito.mock(YtDlpClient.class);
        DownloadStep step = step(ytDlp, douyin, Mockito.mock(TaskService.class));

        BizException e = assertThrows(BizException.class, () -> step.run(ctx(task(43L, tempDir), ops)));

        assertEquals("下载完成但未找到输出文件", e.getMessage());
        verify(ops, never()).addArtifact(anyString(), anyString());
        verify(ops, never()).status(eq(TaskStatus.DOWNLOADING), eq(55), anyString());
    }
}
