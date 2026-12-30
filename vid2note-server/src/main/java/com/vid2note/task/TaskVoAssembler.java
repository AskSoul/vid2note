package com.vid2note.task;

import com.vid2note.file.SignedUrlService;
import com.vid2note.task.dto.TaskVO;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;

/** TaskVO 映射（2026-12-25 T6 从 TaskService.toVO 拆出；行为不变）。 */
@Component
public class TaskVoAssembler {

    private final SignedUrlService signedUrlService;

    public TaskVoAssembler(SignedUrlService signedUrlService) {
        this.signedUrlService = signedUrlService;
    }

    public TaskVO toVO(VideoTask t) {
        // #49/#51（2026-12-04）：工作台封面走稳定签名（1h 网格，不随内存 JWT 过期失效），并给出 hasCover
        String coverFileUrl = null;
        boolean hasCover = false;
        if (t.getFileDir() != null) {
            Path cover = Path.of(t.getFileDir()).resolve("cover.jpg");
            if (Files.isRegularFile(cover)) {
                // 2026-12-06 #69 内存专项：缩略图 cover-s.jpg 就绪时优先给缩略图
                Path thumb = cover.resolveSibling(CoverThumbService.THUMB_NAME);
                coverFileUrl = Files.isRegularFile(thumb)
                        ? signedUrlService.url(t.getUserId(), t.getId(), CoverThumbService.THUMB_NAME)
                        : signedUrlService.url(t.getUserId(), t.getId(), "cover.jpg");
                hasCover = true;
            }
        }
        // #51：无本地封面但登记了远程封面 → 后端签名 cover-proxy
        String coverProxyUrl = null;
        if (coverFileUrl == null && t.getCoverUrl() != null && !t.getCoverUrl().isBlank()) {
            coverProxyUrl = "/api/tasks/" + t.getId() + "/cover-proxy?thumb=1&token="
                    + signedUrlService.sign(t.getUserId(), t.getId(), "cover");
        }
        // 产物存在性（与封面同款：任务目录文件存在即可，列表批量查询零额外 DB 开销）
        boolean hasCues = false;
        boolean hasSummary = false;
        boolean hasMap = false;
        if (t.getFileDir() != null) {
            Path dir = Path.of(t.getFileDir());
            hasCues = Files.isRegularFile(dir.resolve("cues.json"));
            hasSummary = Files.isRegularFile(dir.resolve("summary.md"));
            hasMap = Files.isRegularFile(dir.resolve("map.json"));
        }
        return new TaskVO(t.getId(), t.getTaskType(), t.getPlatform(), t.getSourceUrl(), t.getTitle(),
                t.getCoverUrl(), t.getDuration() == null ? null : t.getDuration().doubleValue(),
                t.getStatus(), t.getProgress(), t.getStepDetail(), t.getErrorCode(), t.getErrorMsg(),
                t.getRetryCount(), t.getArchived() != null && t.getArchived() == 1, t.getCategoryId(),
                t.getGroupId(), t.getBoardOrder(), t.getTemplateId(),
                t.getSkipSummary() != null && t.getSkipSummary() == 1, t.getLangLevel(),
                t.getLang(), t.getCommercialOk(),
                t.getAiLevel(), coverFileUrl, coverProxyUrl,
                t.getNotesGroupId(), t.getNotesBoardOrder(), hasCover,
                // 2026-12-08：发布时间下发（前端卡片可选显示「任务创建时间 / 创作者发布时间」）
                t.getPublishedAt(),
                // #16 C 组展示层：难度指标原始 JSON（前端算 词汇/语速/听力 三维星级）
                t.getLevelMetrics(),
                t.getTaskOrigin() == null ? VideoTask.ORIGIN_MANUAL : t.getTaskOrigin(),
                t.getCreatedAt(), t.getUpdatedAt(),
                hasCues, hasSummary, hasMap);
    }

}
