package com.vid2note.task;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.task.dto.TaskVO;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 本地媒体库（2026-10-25）：浏览宿主挂载目录 + 引用模式建任务（不复制文件，不占磁盘配额）。
 */
@RestController
@RequestMapping("/api/local-media")
public class LocalMediaController {

    private final LocalMediaService localMediaService;

    public LocalMediaController(LocalMediaService localMediaService) {
        this.localMediaService = localMediaService;
    }

    /** 列出目录（dir 空=第一个根目录）：子目录 + 支持格式的音视频文件 */
    @GetMapping("/list")
    public Result<LocalMediaService.MediaListVO> list(@AuthenticationPrincipal LoginUser user,
                                                      @RequestParam(required = false) String dir) {
        return Result.ok(localMediaService.list(user.id(), dir));
    }

    /** 批量引用建任务：paths 为 Windows 绝对路径（须在配置的媒体库目录内） */
    @PostMapping("/import")
    public Result<List<TaskVO>> importTasks(@AuthenticationPrincipal LoginUser user,
                                            @RequestBody LocalMediaService.ImportReq req) {
        return Result.ok(localMediaService.importTasks(user, req));
    }

    /** 递归扫描目录（含子目录）的音视频文件数：引入整个文件夹前的确认弹窗 */
    @GetMapping("/scan-folder")
    public Result<LocalMediaService.FolderScanVO> scanFolder(@AuthenticationPrincipal LoginUser user,
                                                             @RequestParam String dir) {
        return Result.ok(localMediaService.scanFolder(user.id(), dir));
    }

    /** 引入整个文件夹（2026-11-08）：目录建为分组、子目录建为子分组，文件引用建任务归入对应分组 */
    @PostMapping("/import-folder")
    public Result<List<TaskVO>> importFolder(@AuthenticationPrincipal LoginUser user,
                                             @RequestBody LocalMediaService.FolderImportReq req) {
        return Result.ok(localMediaService.importFolder(user, req));
    }
}
