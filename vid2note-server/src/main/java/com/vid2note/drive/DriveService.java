package com.vid2note.drive;

import com.vid2note.common.util.CacheGuard;

import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.user.UserSetting;
import com.vid2note.user.UserSettingMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * #87 网盘（2026-12-15）：百度网盘登录态 / 目录 / 播放直链。
 *
 * 口径：
 * - 只支持自己网盘里的文件（不做分享链接）；首期 M1 = 登录 + 浏览 + 在线播放。
 * - Cookie 复用 SecretCrypto 加密存 user_setting.baidu_pan_cookie_enc（独立存位，不并入六平台 Cookie 卡片）。
 * - bdstoken / dlink 都做短缓存；接口报「登录失效」时清缓存重取一次，避免用户手动重登。
 */
@Service
public class DriveService {

    private static final Logger log = LoggerFactory.getLogger(DriveService.class);
    private static final long TOKEN_TTL_MS = 10 * 60 * 1000L;
    private static final long DLINK_TTL_MS = 5 * 60 * 1000L;
    /** Cookie 预热/回收 Set-Cookie 的最小间隔：太频繁会拖慢每次列表/播放 */
    private static final long PAN_REFRESH_MIN_MS = 60_000L;
    private static final Pattern COOKIE_NAME = Pattern.compile("[A-Za-z0-9_$]+");

    private final UserSettingMapper settingMapper;
    private final SecretCrypto crypto;
    private final BaiduPanClient pan;
    private final com.vid2note.task.VideoTaskMapper videoTaskMapper;

    private final Map<Long, CachedToken> tokenCache = new ConcurrentHashMap<>();
    private final Map<String, CachedDlink> dlinkCache = new ConcurrentHashMap<>();
    /** 上次访问 pan 首页回收 Cookie 的时间（每用户） */
    private final Map<Long, Long> lastPanRefresh = new ConcurrentHashMap<>();

    public DriveService(UserSettingMapper settingMapper, SecretCrypto crypto, BaiduPanClient pan,
                        com.vid2note.task.VideoTaskMapper videoTaskMapper) {
        this.settingMapper = settingMapper;
        this.crypto = crypto;
        this.pan = pan;
        this.videoTaskMapper = videoTaskMapper;
    }

    private record CachedToken(String token, long expiresAt) {
    }

    private record CachedDlink(String link, long expiresAt) {
    }

    // ==================== 登录态 ====================

    public DriveDtos.StatusVO status(long userId) {
        String cookie = cookieOfOrNull(userId);
        if (cookie == null) {
            return new DriveDtos.StatusVO(false, null, null);
        }
        CachedToken cached = tokenCache.get(userId);
        if (cached != null && cached.expiresAt() > System.currentTimeMillis()) {
            return new DriveDtos.StatusVO(true, true, null);
        }
        try {
            log.info("网盘登录态校验: userId={}, cookie={}", userId, summarizeCookie(cookie));
            String token = pan.bdstoken(cookie);
            CacheGuard.clearIfOver(tokenCache, 2000); tokenCache.put(userId, new CachedToken(token, System.currentTimeMillis() + TOKEN_TTL_MS));
            return new DriveDtos.StatusVO(true, true, null);
        } catch (BizException e) {
            tokenCache.remove(userId);
            // 失效不一定真死：先访问一次 pan 首页回收 Set-Cookie（PANPSC 等会轮换），再重试
            try {
                String refreshed = refreshCookieNow(userId);
                if (refreshed != null && !refreshed.equals(cookie)) {
                    String token = pan.bdstoken(refreshed);
                    CacheGuard.clearIfOver(tokenCache, 2000); tokenCache.put(userId, new CachedToken(token, System.currentTimeMillis() + TOKEN_TTL_MS));
                    log.info("网盘登录态经 Cookie 刷新后恢复: userId={}", userId);
                    return new DriveDtos.StatusVO(true, true, null);
                }
            } catch (Exception retryErr) {
                log.warn("网盘登录态刷新重试失败: userId={}, detail={}", userId, retryErr.getMessage());
            }
            return new DriveDtos.StatusVO(true, false, e.getMessage());
        }
    }

    /** 粘贴导入：先清洗 + 校验（bdstoken），通过才落库，给用户即时反馈 */
    public DriveDtos.StatusVO importCookie(long userId, String raw) {
        String cookie = sanitizeCookie(raw);
        if (cookie == null) {
            throw new BizException("Cookie 内容无效：至少需要包含 BDUSS=<值>");
        }
        String token;
        try {
            token = pan.bdstoken(cookie);
        } catch (BizException e) {
            throw new BizException("Cookie 校验失败：" + e.getMessage());
        }
        saveCookieText(userId, cookie);
        CacheGuard.clearIfOver(tokenCache, 2000); tokenCache.put(userId, new CachedToken(token, System.currentTimeMillis() + TOKEN_TTL_MS));
        lastPanRefresh.remove(userId);
        return new DriveDtos.StatusVO(true, true, null);
    }

    /** 扫码成功后的落库入口：扫码链路已经拿到 BDUSS，不在这里再打一次百度接口（避免网络抖动丢登录） */
    public void saveLoginCookie(long userId, String raw) {
        String cookie = sanitizeCookie(raw);
        if (cookie == null) {
            throw new BizException("扫码登录成功但 Cookie 缺少 BDUSS");
        }
        saveCookieText(userId, cookie);
        tokenCache.remove(userId);
        lastPanRefresh.remove(userId);
        dlinkCache.keySet().removeIf(k -> k.startsWith(userId + ":"));
    }

    public void logout(long userId) {
        settingMapper.clearBaiduPanCookie(userId);
        tokenCache.remove(userId);
        lastPanRefresh.remove(userId);
        dlinkCache.keySet().removeIf(k -> k.startsWith(userId + ":"));
    }

    /** 流式代理需要原始 Cookie（仅后端使用，不通过接口下发） */
    public String cookieOf(long userId) {
        String c = cookieOfOrNull(userId);
        if (c == null) {
            throw new BizException("尚未连接百度网盘，请先在「网盘」页扫码或粘贴 Cookie");
        }
        return c;
    }

    /** 拉流前取 Cookie：超过 1 分钟未预热则先回收一次 Set-Cookie（播放中途也可能轮换） */
    public String cookieForStream(long userId) {
        return refreshedCookie(userId);
    }

    /**
     * #87 M2：把网盘视频整份下载到本地文件（生成笔记用）。
     * 支持断点续传（已有部分文件用 Range 续）、直链失效重取一次、取消检查；progress 回调 0~100。
     */
    public void downloadToFile(long userId, String path, java.nio.file.Path dest,
                               java.util.function.IntConsumer progress,
                               java.util.concurrent.atomic.AtomicBoolean cancel) {
        try {
            java.nio.file.Files.createDirectories(dest.getParent());
        } catch (Exception e) {
            throw new BizException("创建任务目录失败");
        }
        String cookie = cookieForStream(userId);
        String link = dlink(userId, path, false);
        long existing = 0;
        try {
            if (java.nio.file.Files.isRegularFile(dest)) existing = java.nio.file.Files.size(dest);
        } catch (Exception ignored) {
            existing = 0;
        }
        String range = existing > 0 ? "bytes=" + existing + "-" : null;
        java.net.http.HttpResponse<java.io.InputStream> resp = null;
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    resp = pan.openStream(cookie, link, range, java.time.Duration.ofHours(2));
                } catch (Exception e) {
                    if (attempt == 0) {
                        invalidateDlink(userId, path);
                        link = dlink(userId, path, true);
                        cookie = cookieForStream(userId);
                        continue;
                    }
                    throw new BizException("网盘视频下载失败：" + e.getMessage());
                }
                int code = resp.statusCode();
                if (code == 403 || code == 404 || code == 410) {
                    closeQuietly(resp);
                    invalidateDlink(userId, path);
                    link = dlink(userId, path, true);
                    cookie = cookieForStream(userId);
                    resp = null;
                    continue;
                }
                if (code == 416 && existing > 0) {
                    // 本地残留与远端不一致：清掉重下
                    closeQuietly(resp);
                    resp = null;
                    existing = 0;
                    range = null;
                    try { java.nio.file.Files.deleteIfExists(dest); } catch (Exception ignored) { }
                    continue;
                }
                break;
            }
            if (resp == null || (resp.statusCode() != 200 && resp.statusCode() != 206)) {
                int code = resp == null ? -1 : resp.statusCode();
                closeQuietly(resp);
                throw new BizException("网盘视频下载失败（HTTP " + code + "）");
            }
            if (resp.statusCode() == 200) {
                existing = 0; // 服务端没接受 Range，从头写
            }
            long total = -1;
            java.util.Optional<String> cl = resp.headers().firstValue("Content-Length");
            if (cl.isPresent()) {
                try { total = Long.parseLong(cl.get().trim()) + existing; } catch (Exception ignored) { }
            }
            int lastPct = -1;
            try (java.io.InputStream in = resp.body();
                 java.io.OutputStream out = java.nio.file.Files.newOutputStream(dest,
                         java.nio.file.StandardOpenOption.CREATE,
                         java.nio.file.StandardOpenOption.WRITE,
                         existing > 0 ? java.nio.file.StandardOpenOption.APPEND
                                 : java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
                byte[] buf = new byte[256 * 1024];
                long written = existing;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancel != null && cancel.get()) {
                        throw new BizException("TASK_CANCELLED");
                    }
                    out.write(buf, 0, n);
                    written += n;
                    if (progress != null && total > 0) {
                        int pct = (int) Math.min(100, written * 100 / total);
                        if (pct != lastPct) {
                            lastPct = pct;
                            progress.accept(pct);
                        }
                    }
                }
            }
            if (progress != null && lastPct < 100) progress.accept(100);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("网盘视频下载失败：" + e.getMessage());
        }
    }

    private static void closeQuietly(java.net.http.HttpResponse<java.io.InputStream> r) {
        try {
            if (r != null && r.body() != null) r.body().close();
        } catch (Exception ignored) {
        }
    }

    // ==================== 目录 / 直链 ====================

    public DriveDtos.ListVO list(long userId, String dir, boolean onlyVideo) {
        String d = BaiduPanClient.normalizeDir(dir);
        BaiduPanClient.ListResult r = withAuthRetry(userId, (cookie, token) -> pan.list(cookie, token, d));
        // 任务映射：按 sourceUrl 里的 path 反查该用户所有未删除的 netdisk 任务（同一文件取最新）
        java.util.Map<String, com.vid2note.task.VideoTask> byPath = new java.util.HashMap<>();
        java.util.List<com.vid2note.task.VideoTask> tasks = videoTaskMapper.selectList(
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<com.vid2note.task.VideoTask>lambdaQuery()
                        .eq(com.vid2note.task.VideoTask::getUserId, userId)
                        .eq(com.vid2note.task.VideoTask::getPlatform, com.vid2note.common.util.Platforms.NETDISK)
                        .ne(com.vid2note.task.VideoTask::getStatus, com.vid2note.task.TaskStatus.DELETED)
                        .orderByDesc(com.vid2note.task.VideoTask::getId));
        for (com.vid2note.task.VideoTask t : tasks) {
            String p = BaiduPanClient.pathOfUrl(t.getSourceUrl());
            if (p != null) byPath.putIfAbsent(p, t);
        }
        var entries = (onlyVideo
                ? r.entries().stream().filter(f -> f.isDir() || f.isVideo())
                : r.entries().stream())
                .map(f -> {
                    com.vid2note.task.VideoTask t = byPath.get(f.path());
                    return t == null ? f : new DriveDtos.FileVO(f.name(), f.path(), f.isDir(), f.isVideo(),
                            f.size(), f.mtime(), f.thumb(), t.getId(), t.getStatus(), t.getProgress());
                })
                .toList();
        return new DriveDtos.ListVO(r.dir(), BaiduPanClient.parentOf(r.dir()), entries, onlyVideo);
    }

    public String dlink(long userId, String path, boolean refresh) {
        if (path == null || path.isBlank() || !path.startsWith("/")) {
            throw new BizException("文件路径无效");
        }
        String key = userId + ":" + path;
        long now = System.currentTimeMillis();
        if (!refresh) {
            CachedDlink c = dlinkCache.get(key);
            if (c != null && c.expiresAt > now) return c.link();
        }
        String link = withAuthRetry(userId, (cookie, token) -> pan.dlink(cookie, token, path));
        CacheGuard.clearIfOver(dlinkCache, 2000);
        dlinkCache.put(key, new CachedDlink(link, now + DLINK_TTL_MS));
        return link;
    }

    /** 直链失效（403/404）时清缓存，下一次请求重取 */
    public void invalidateDlink(long userId, String path) {
        dlinkCache.remove(userId + ":" + path);
    }

    // ==================== 内部 ====================

    private interface TokenCall<T> {
        T call(String cookie, String token);
    }

    /** bdstoken 缓存 + Cookie 轮换回收 + 一次重试：接口报登录失效时刷新 Cookie/token 再试 */
    private <T> T withAuthRetry(long userId, TokenCall<T> call) {
        String cookie = refreshedCookie(userId);
        String token = tokenFor(userId, cookie, false);
        try {
            return call.call(cookie, token);
        } catch (BizException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (!m.contains("登录已失效") && !m.contains("登录态无效")) throw e;
            cookie = refreshCookieNow(userId);
            token = tokenFor(userId, cookie, true);
            return call.call(cookie, token);
        }
    }

    /** 读取 Cookie；距上次 pan 预热超过 1 分钟则先去回收一次 Set-Cookie（模拟浏览器写回 jar） */
    private String refreshedCookie(long userId) {
        String cookie = cookieOf(userId);
        Long at = lastPanRefresh.get(userId);
        if (at != null && System.currentTimeMillis() - at < PAN_REFRESH_MIN_MS) {
            return cookie;
        }
        return refreshCookieNow(userId);
    }

    /** 立即访问一次 pan 首页回收 Set-Cookie，若有变化则加密回写；返回最新 Cookie */
    private String refreshCookieNow(long userId) {
        String cookie = cookieOfOrNull(userId);
        if (cookie == null) {
            throw new BizException("尚未连接百度网盘，请先粘贴 Cookie");
        }
        String updated = pan.refreshPanCookies(cookie);
        if (updated != null && !updated.equals(cookie)) {
            saveCookieText(userId, updated);
            log.info("网盘 Cookie 已回收轮换: userId={}, before={}, after={}",
                    userId, summarizeCookie(cookie), summarizeCookie(updated));
            cookie = updated;
        }
        CacheGuard.clearIfOver(lastPanRefresh, 2000);
        lastPanRefresh.put(userId, System.currentTimeMillis());
        return cookie;
    }

    private String tokenFor(long userId, String cookie, boolean refresh) {
        long now = System.currentTimeMillis();
        if (!refresh) {
            CachedToken c = tokenCache.get(userId);
            if (c != null && c.expiresAt > now) return c.token();
        }
        String token = pan.bdstoken(cookie);
        CacheGuard.clearIfOver(tokenCache, 2000); tokenCache.put(userId, new CachedToken(token, now + TOKEN_TTL_MS));
        return token;
    }

    /** 仅用于诊断：输出 Cookie 名称与值长度，绝不打印值本身 */
    private static String summarizeCookie(String cookie) {
        if (cookie == null) return "null";
        StringBuilder sb = new StringBuilder();
        for (String part : cookie.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(p, 0, eq).append('(').append(p.length() - eq - 1).append(')');
        }
        return sb.toString();
    }

    private String cookieOfOrNull(long userId) {
        UserSetting s = settingMapper.selectById(userId);
        if (s == null || s.getBaiduPanCookieEnc() == null) return null;
        try {
            String c = crypto.decrypt(s.getBaiduPanCookieEnc());
            return c == null || c.isBlank() ? null : c;
        } catch (Exception e) {
            log.warn("百度网盘 Cookie 解密失败: userId={}", userId);
            return null;
        }
    }

    private void saveCookieText(long userId, String cookie) {
        UserSetting s = settingMapper.selectById(userId);
        boolean insert = s == null;
        if (insert) {
            s = new UserSetting();
            s.setUserId(userId);
            s.setNoSummary(0);
        }
        s.setBaiduPanCookieEnc(crypto.encrypt(cookie));
        s.setUpdatedAt(LocalDateTime.now());
        if (insert) settingMapper.insert(s);
        else settingMapper.updateById(s);
    }

    /** 清洗粘贴的 Cookie：去 "Cookie:" 前缀、按 ; 拆分、只留合法 name=value、至少要有 BDUSS */
    public static String sanitizeCookie(String raw) {
        if (raw == null) return null;
        String text = raw.trim();
        if (text.regionMatches(true, 0, "Cookie:", 0, 7)) text = text.substring(7).trim();
        text = text.replace('\n', ';').replace('\r', ';');
        StringBuilder sb = new StringBuilder();
        boolean hasBduss = false;
        for (String part : text.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            String name = p.substring(0, eq).trim();
            String value = p.substring(eq + 1).trim();
            if (!COOKIE_NAME.matcher(name).matches() || value.isEmpty()) continue;
            if (name.equals("BDUSS")) hasBduss = true;
            if (sb.length() > 0) sb.append("; ");
            sb.append(name).append('=').append(value);
        }
        return hasBduss ? sb.toString() : null;
    }
}
