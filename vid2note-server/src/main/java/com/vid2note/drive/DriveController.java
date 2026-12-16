package com.vid2note.drive;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.common.exception.BizException;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpResponse;
import java.util.Locale;
import java.util.Map;

/**
 * #87 网盘（2026-12-15，M1）：百度网盘登录 / 目录浏览 / 在线播放（流式代理）。
 *
 * 前端入口 /drive（员工侧）；买家无此入口，后端也挡一道（该功能用自己账号的 Cookie）。
 */
@RestController
@RequestMapping("/api/drive")
public class DriveController {

    private static final Logger log = LoggerFactory.getLogger(DriveController.class);

    private static final Map<String, String> VIDEO_TYPES = Map.ofEntries(
            Map.entry("mp4", "video/mp4"), Map.entry("m4v", "video/mp4"),
            Map.entry("mkv", "video/x-matroska"), Map.entry("webm", "video/webm"),
            Map.entry("mov", "video/quicktime"), Map.entry("avi", "video/x-msvideo"),
            Map.entry("flv", "video/x-flv"), Map.entry("ts", "video/mp2t"),
            Map.entry("wmv", "video/x-ms-wmv"), Map.entry("rmvb", "application/vnd.rn-realmedia-vbr"),
            Map.entry("mpg", "video/mpeg"), Map.entry("mpeg", "video/mpeg"),
            Map.entry("3gp", "video/3gpp"), Map.entry("m2ts", "video/mp2t"));

    private final DriveService service;
    private final BaiduPanClient pan;
    private final BaiduQrLoginService qr;
    private final com.vid2note.task.TaskService taskService;

    public DriveController(DriveService service, BaiduPanClient pan, BaiduQrLoginService qr,
                           com.vid2note.task.TaskService taskService) {
        this.service = service;
        this.pan = pan;
        this.qr = qr;
        this.taskService = taskService;
    }

    @GetMapping("/status")
    public Result<DriveDtos.StatusVO> status(@AuthenticationPrincipal LoginUser user) {
        requireStaff(user);
        return Result.ok(service.status(user.id()));
    }

    /** 粘贴 Cookie 导入（扫码失败/不想扫时的兜底） */
    @PostMapping("/login/cookie")
    public Result<DriveDtos.StatusVO> importCookie(@AuthenticationPrincipal LoginUser user,
                                                   @RequestBody DriveDtos.CookieReq req) {
        requireStaff(user);
        return Result.ok(service.importCookie(user.id(), req == null ? null : req.cookie()));
    }

    /** 创建扫码会话（二维码 data URL 随响应返回） */
    @PostMapping("/login/qr")
    public Result<DriveDtos.QrStartVO> startQr(@AuthenticationPrincipal LoginUser user) {
        requireStaff(user);
        return Result.ok(qr.start(user.id()));
    }

    /** 轮询扫码状态（百度侧长轮询，单次最多挂 ~35s） */
    @GetMapping("/login/qr/{sessionId}")
    public Result<DriveDtos.QrPollVO> pollQr(@AuthenticationPrincipal LoginUser user,
                                            @PathVariable String sessionId) {
        requireStaff(user);
        return Result.ok(qr.poll(user.id(), sessionId));
    }

    @PostMapping("/logout")
    public Result<Void> logout(@AuthenticationPrincipal LoginUser user) {
        requireStaff(user);
        service.logout(user.id());
        return Result.ok(null);
    }

    @GetMapping("/list")
    public Result<DriveDtos.ListVO> list(@AuthenticationPrincipal LoginUser user,
                                         @RequestParam(defaultValue = "/") String dir,
                                         @RequestParam(defaultValue = "true") boolean onlyVideo) {
        requireStaff(user);
        return Result.ok(service.list(user.id(), dir, onlyVideo));
    }

    /** #87 M2：网盘视频 → 生成笔记任务（完整视频由流水线网盘分支下载，之后复用转写/总结管线） */
    @PostMapping("/create-task")
    public Result<Long> createTask(@AuthenticationPrincipal LoginUser user,
                                   @RequestBody DriveDtos.CreateTaskReq req) {
        requireStaff(user);
        if (req == null) {
            throw new BizException("缺少文件路径");
        }
        return Result.ok(taskService.createNetdiskTask(user, req.path(), req.title(), req.templateId()).id());
    }

    /**
     * 在线播放代理：转发 Range 分片；直链失效（403/404/410）时自动重取一次。
     * 不走前端直连百度 dlink（CORS/Referer/失效处理都在后端收口）。
     */
    @GetMapping("/stream")
    public void stream(@AuthenticationPrincipal LoginUser user,
                       @RequestParam String path,
                       @RequestHeader(value = "Range", required = false) String range,
                       HttpServletResponse resp) throws IOException {
        requireStaff(user);
        String cookie = service.cookieForStream(user.id());
        String link = service.dlink(user.id(), path, false);
        HttpResponse<InputStream> r = open(cookie, link, range);
        if (r.statusCode() == 403 || r.statusCode() == 404 || r.statusCode() == 410) {
            closeQuietly(r);
            service.invalidateDlink(user.id(), path);
            link = service.dlink(user.id(), path, true);
            r = open(cookie, link, range);
        }
        if (r.statusCode() != 200 && r.statusCode() != 206) {
            closeQuietly(r);
            log.warn("百度网盘拉流失败: path={}, status={}", path, r.statusCode());
            resp.sendError(HttpServletResponse.SC_BAD_GATEWAY, "网盘拉流失败（HTTP " + r.statusCode() + "）");
            return;
        }
        resp.setStatus(r.statusCode());
        r.headers().firstValue("Content-Type").ifPresent(t -> {
            if (t != null && !t.isBlank() && !t.startsWith("application/octet-stream")) {
                resp.setHeader("Content-Type", t);
            }
        });
        if (resp.getContentType() == null) {
            resp.setContentType(typeOf(path));
        }
        r.headers().firstValue("Content-Length").ifPresent(v -> resp.setHeader("Content-Length", v));
        r.headers().firstValue("Content-Range").ifPresent(v -> resp.setHeader("Content-Range", v));
        r.headers().firstValue("Last-Modified").ifPresent(v -> resp.setHeader("Last-Modified", v));
        resp.setHeader("Accept-Ranges", "bytes");
        resp.setHeader("Cache-Control", "no-store");
        try (InputStream in = r.body()) {
            in.transferTo(resp.getOutputStream());
        } catch (IOException e) {
            // 用户拖进度条/关闭播放器会主动断开，不是错误
            log.debug("网盘拉流中断（客户端断开）: path={}", path);
        }
    }

    private HttpResponse<InputStream> open(String cookie, String link, String range) throws IOException {
        try {
            return pan.openStream(cookie, link, range);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("请求网盘直链失败", e);
        }
    }

    private static void closeQuietly(HttpResponse<InputStream> r) {
        try {
            if (r != null && r.body() != null) r.body().close();
        } catch (IOException ignored) {
            /* ignore */
        }
    }

    private static String typeOf(String path) {
        String name = path == null ? "" : path;
        int i = name.lastIndexOf('.');
        String ext = i < 0 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT);
        return VIDEO_TYPES.getOrDefault(ext, "application/octet-stream");
    }

    private static void requireStaff(LoginUser user) {
        if (user == null || !user.isStaff()) {
            throw new BizException("网盘功能仅员工可用");
        }
    }
}
