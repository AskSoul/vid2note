package com.vid2note.drive;

import java.util.List;

/** #87 网盘（2026-12-15）：接口 DTO。 */
public final class DriveDtos {

    private DriveDtos() {
    }

    /** 连接状态：connected=是否存过 Cookie；valid=最近一次校验是否可用（未校验时 null） */
    public record StatusVO(boolean connected, Boolean valid, String message) {
    }

    /** 扫码登录会话：二维码直接给 data URL（<img> 带不了 JWT，不让前端再请求受保护图片接口） */
    public record QrStartVO(String sessionId, String imageDataUrl, int expiresIn) {
    }

    /** 扫码状态：waiting / scanned / confirmed / expired / error */
    public record QrPollVO(String status, String message) {
    }

    public record CookieReq(String cookie) {
    }

    /** #87 M2：从网盘视频生成笔记（path=网盘完整路径；title 可选；templateId 可选） */
    public record CreateTaskReq(String path, String title, Long templateId) {
    }

    /** 网盘文件条目：isDir=文件夹；isVideo=可在线播放；mtime=epoch 秒（可能为空）；
     *  taskId/taskStatus/taskProgress=该文件已生成的笔记任务（没有则 null），供按钮「生成/生成中/打开/重试」 */
    public record FileVO(String name, String path, boolean isDir, boolean isVideo,
                         long size, Long mtime, String thumb,
                         Long taskId, String taskStatus, Integer taskProgress) {
    }

    public record ListVO(String dir, String parent, List<FileVO> entries, boolean onlyVideo) {
    }
}
