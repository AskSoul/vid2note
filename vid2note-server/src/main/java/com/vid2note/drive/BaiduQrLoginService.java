package com.vid2note.drive;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * #87 网盘（2026-12-15）：百度 Passport 扫码登录（协议级，实验性）。
 *
 * 流程（照百度网页版登录 JS，2026-12-15 本机原型实测全链路通过）：
 * 1. GET passport.baidu.com/v2/api/getqrcode?lp=pc&qrloginfrom=pc&gid=…&tpl=netdisk → sign + 二维码
 * 2. GET passport.baidu.com/v2/api/qrcode?sign=… → 二维码 PNG（前端用 data URL 展示）
 * 3. GET passport.baidu.com/channel/unicast?channel_id=sign&gid=…&tpl=netdisk… → 长轮询
 *    channel_v.status：1=已扫码待确认，0=确认（此时 v=bduss 临时凭证），2=过期/取消
 * 4. GET passport.baidu.com/v3/login/main/qrbdusslogin?bduss=<v>&u=…&loginVersion=v4&qrcode=1&tpl=netdisk
 *    → 响应 Set-Cookie 下发 BDUSS/STOKEN/PTOKEN 等；从 CookieManager 取出来存库
 *
 * 非官方公开协议：接口/风控可能变；扫码失败时前端引导改用「粘贴 Cookie」。
 */
@Service
public class BaiduQrLoginService {

    private static final Logger log = LoggerFactory.getLogger(BaiduQrLoginService.class);
    private static final ObjectMapper OM = new ObjectMapper();
    private static final String UA = BaiduPanClient.WEB_UA;
    private static final int SESSION_TTL_MS = 10 * 60 * 1000;
    private static final int QR_TTL_SECONDS = 120;

    private record ExchangeAttempt(String name, String url, String referer) {
    }

    private final DriveService driveService;
    private final Map<String, QrSession> sessions = new ConcurrentHashMap<>();

    public BaiduQrLoginService(DriveService driveService) {
        this.driveService = driveService;
    }

    private static final class QrSession {
        final String id;
        final long userId;
        final String gid;
        final String sign;
        final long createdAt = System.currentTimeMillis();
        final CookieManager cookieManager;
        final HttpClient http;
        final AtomicBoolean polling = new AtomicBoolean(false);
        volatile String status = "waiting";

        QrSession(String id, long userId, String gid, String sign,
                  CookieManager cookieManager, HttpClient http) {
            this.id = id;
            this.userId = userId;
            this.gid = gid;
            this.sign = sign;
            this.cookieManager = cookieManager;
            this.http = http;
        }
    }

    /** 创建扫码会话，返回二维码 data URL（<img> 不能带 JWT，所以图片由后端取回转 base64） */
    public DriveDtos.QrStartVO start(long userId) {
        cleanupExpired();
        String gid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        // ★必须用「带 CookieManager 的同一个 client」拿二维码：getqrcode 会下发 BAIDUID，
        // 后续长轮询/换取登录态要带上；用临时 client 会丢 Cookie（2026-12-15 原型踩过）。
        CookieManager cm = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .cookieHandler(cm)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        String url = "https://passport.baidu.com/v2/api/getqrcode?lp=pc&qrloginfrom=pc"
                + "&gid=" + BaiduPanClient.enc(gid)
                + "&apiver=v3&tt=" + System.currentTimeMillis()
                + "&tpl=netdisk";
        JsonNode root = parseJsonp(sendGet(http, url, 15_000));
        int errno = root.path("errno").asInt(-1);
        String sign = root.path("sign").asText("");
        if (errno != 0 || sign.isBlank()) {
            throw new BizException("获取百度登录二维码失败（errno=" + errno + "），请稍后重试或改用粘贴 Cookie");
        }
        QrSession s = new QrSession(UUID.randomUUID().toString(), userId, gid, sign, cm, http);
        sessions.put(s.id, s);
        String imageUrl = "https://passport.baidu.com/v2/api/qrcode?sign=" + BaiduPanClient.enc(sign)
                + "&lp=pc&qrloginfrom=pc";
        String dataUrl;
        try {
            HttpResponse<byte[]> img = s.http.send(HttpRequest.newBuilder(URI.create(imageUrl))
                    .timeout(Duration.ofSeconds(15))
                    .header("User-Agent", UA)
                    .header("Referer", "https://pan.baidu.com/")
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            if (img.statusCode() != 200 || img.body() == null || img.body().length == 0) {
                throw new IllegalStateException("HTTP " + img.statusCode());
            }
            String type = img.headers().firstValue("content-type").orElse("image/png");
            dataUrl = "data:" + type + ";base64," + Base64.getEncoder().encodeToString(img.body());
        } catch (Exception e) {
            sessions.remove(s.id);
            log.warn("百度二维码图片获取失败: {}", e.getMessage());
            throw new BizException("获取二维码图片失败，请稍后重试或改用粘贴 Cookie");
        }
        log.info("百度网盘扫码会话已创建: userId={}", userId);
        return new DriveDtos.QrStartVO(s.id, dataUrl, QR_TTL_SECONDS);
    }

    /** 单步轮询（前端 await；百度侧是长轮询，最多挂 ~35s） */
    public DriveDtos.QrPollVO poll(long userId, String sessionId) {
        cleanupExpired();
        QrSession s = sessions.get(sessionId);
        if (s == null || s.userId != userId) {
            return new DriveDtos.QrPollVO("expired", "二维码已过期，请刷新");
        }
        if (!s.polling.compareAndSet(false, true)) {
            return new DriveDtos.QrPollVO("waiting", "等待扫码…");
        }
        try {
            String url = "https://passport.baidu.com/channel/unicast?channel_id=" + BaiduPanClient.enc(s.sign)
                    + "&gid=" + BaiduPanClient.enc(s.gid)
                    + "&tpl=netdisk&_sdkFrom=1&apiver=v3&tt=" + System.currentTimeMillis()
                    + "&callback=cb";
            JsonNode root;
            try {
                root = parseJsonp(sendGet(s.http, url, 40_000));
            } catch (Exception e) {
                // 长轮询超时属于正常：让前端继续下一轮
                return new DriveDtos.QrPollVO("waiting", "等待扫码…");
            }
            int errno = root.path("errno").asInt(-1);
            JsonNode cv = root.path("channel_v");
            if (cv.isTextual()) {
                try { cv = OM.readTree(cv.asText()); } catch (Exception ignored) { cv = OM.nullNode(); }
            }
            int st = cv.path("status").asInt(-1);
            if (errno == 0 && st == 1) {
                s.status = "scanned";
                return new DriveDtos.QrPollVO("scanned", "已扫码，请在手机上确认登录");
            }
            if (errno == 0 && st == 2) {
                s.status = "expired";
                sessions.remove(s.id);
                return new DriveDtos.QrPollVO("expired", "二维码已过期，请刷新");
            }
            if (errno == 0 && st == 0) {
                String v = cv.path("v").asText("");
                // ★必须按 JS 的 `d.channel_v.u || me.config.u` 真值口径：
                // Jackson 的 asText(default) 对「字段存在但为空串」不会回退，空 u 会让百度把登录态
                // 落到 passport.baidu.com（2026-12-15 线上实测：兑换返回 data.u=passport、网盘接口 errno=-6）。
                String u = cv.path("u").asText("");
                if (u.isBlank() || u.contains("passport.baidu.com")) u = "https://pan.baidu.com/";
                if (v.isBlank()) {
                    return new DriveDtos.QrPollVO("error", "扫码确认成功但没拿到登录凭证，请重试");
                }
                log.info("百度网盘扫码确认: userId={}, u={}, vLen={}", userId, u, v.length());
                long ts = System.currentTimeMillis();
                String v3 = "https://passport.baidu.com/v3/login/main/qrbdusslogin?v=" + ts
                        + "&bduss=" + BaiduPanClient.enc(v)
                        + "&u=" + BaiduPanClient.enc(u)
                        + "&loginVersion=v4&qrcode=1&tpl=netdisk";
                // JS 里注释掉的旧接口：v3 被拦/改行为时作为备选
                String v2 = "https://passport.baidu.com/v2/api/bdusslogin?bduss=" + BaiduPanClient.enc(v)
                        + "&u=" + BaiduPanClient.enc(u)
                        + "&loginVersion=v4&qrcode=1&tpl=netdisk";
                List<ExchangeAttempt> attempts = List.of(
                        new ExchangeAttempt("v3+cb", v3 + "&callback=cb", "https://pan.baidu.com/"),
                        new ExchangeAttempt("v3+passportRef", v3 + "&callback=cb", "https://passport.baidu.com/"),
                        new ExchangeAttempt("v3-json", v3, "https://pan.baidu.com/"),
                        new ExchangeAttempt("v2+cb", v2 + "&callback=cb", "https://pan.baidu.com/"));
                String lastCookie = null;
                String lastDetail = "v3/v2 均未通过";
                boolean warmedPan = false;
                for (ExchangeAttempt a : attempts) {
                    HttpResponse<String> resp = null;
                    JsonNode ex = null;
                    String body = null;
                    Exception err = null;
                    try {
                        resp = sendGetRaw(s.http, a.url(), 20_000, a.referer());
                        body = resp.body();
                        ex = parseJsonp(body);
                    } catch (Exception e) {
                        err = e;
                    }
                    int status = resp == null ? -1 : resp.statusCode();
                    // 百度兑换成功的 body 是 JS 对象字面量（单引号键、尾逗号），Jackson 严格 JSON 解析会失败；
                    // 用正则兜底嗅一下 errInfo.no，避免日志把「成功」误报成 -1。
                    int no = ex == null ? sniffErrInfoNo(body)
                            : ex.path("errInfo").path("no").asInt(ex.path("errno").asInt(-1));
                    String cookie = collectCookies(s);
                    boolean hasBduss = cookie != null && cookie.contains("BDUSS=");
                    log.info("百度网盘扫码换取登录态: userId={}, attempt={}, status={}, errInfoNo={}, hasBduss={}",
                            userId, a.name(), status, no, hasBduss);
                    if (no == 0 || hasBduss) {
                        // ★关键一步（2026-12-15 线上实测）：Passport 兑换只拿到账号级 Cookie（BDUSS/STOKEN），
                        // 网盘接口还需要 pan.baidu.com 首次访问时下发的 csrfToken 等；
                        // 浏览器兑换后 JS 会 `window.location.href=data.u` 跳网盘首页，必须补这一步。
                        if (!warmedPan) {
                            warmedPan = true;
                            try {
                                HttpResponse<String> wr = sendGetRaw(s.http,
                                        "https://pan.baidu.com/disk/main", 20_000, "https://pan.baidu.com/");
                                log.info("百度网盘登录后预热: userId={}, status={}", userId, wr.statusCode());
                            } catch (Exception we) {
                                log.warn("百度网盘登录后预热失败: userId={}, detail={}", userId, we.getMessage());
                            }
                            cookie = collectCookies(s);
                            hasBduss = cookie != null && cookie.contains("BDUSS=");
                        }
                        if (hasBduss && !cookie.equals(lastCookie)) {
                            lastCookie = cookie;
                            try {
                                // 真实验证：bdstoken 通过才落库（避免把扫码阶段的 guest BDUSS 当登录成功存下来）
                                driveService.importCookie(userId, cookie);
                                s.status = "confirmed";
                                sessions.remove(s.id);
                                log.info("百度网盘扫码登录成功: userId={}, attempt={}", userId, a.name());
                                return new DriveDtos.QrPollVO("confirmed", "登录成功");
                            } catch (Exception ve) {
                                lastDetail = ve.getMessage();
                                log.warn("百度网盘扫码 Cookie 校验失败: userId={}, attempt={}, detail={}",
                                        userId, a.name(), ve.getMessage());
                            }
                        } else if (no == 0) {
                            lastDetail = "登录成功但 Cookie 无效";
                        }
                    }
                    if (ex == null) {
                        log.warn("百度网盘换取登录态响应无法解析: userId={}, attempt={}, status={}, body={}",
                                userId, a.name(), status, abbreviate(body));
                    }
                }
                log.warn("百度网盘换取登录态失败: userId={}, detail={}", userId, lastDetail);
                return new DriveDtos.QrPollVO("error",
                        "换取登录态失败（" + (lastDetail == null ? "未知原因" : lastDetail) + "），请重试或改用粘贴 Cookie");
            }
            s.status = "waiting";
            return new DriveDtos.QrPollVO("waiting", "等待扫码…");
        } finally {
            s.polling.set(false);
        }
    }

    private String sendGet(HttpClient client, String url, int timeoutMs) {
        HttpResponse<String> r = sendGetRaw(client, url, timeoutMs);
        if (r.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + r.statusCode());
        }
        return r.body();
    }

    /** 不校验状态码的 GET：换取登录态在 302/HTML 时也要能拿到 Set-Cookie 判定成功 */
    private HttpResponse<String> sendGetRaw(HttpClient client, String url, int timeoutMs) {
        return sendGetRaw(client, url, timeoutMs, "https://pan.baidu.com/");
    }

    private HttpResponse<String> sendGetRaw(HttpClient client, String url, int timeoutMs, String referer) {
        HttpClient c = client == null ? HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build() : client;
        try {
            return c.send(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("User-Agent", UA)
                    .header("Referer", referer)
                    .header("Accept", "*/*")
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("扫码请求被中断");
        } catch (Exception e) {
            throw new BizException("扫码请求失败：" + e.getMessage());
        }
    }

    /** 从百度 JS 对象字面量里嗅 errInfo.no（严格 JSON 解析失败时用） */
    private static int sniffErrInfoNo(String body) {
        if (body == null) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"no\"\\s*:\\s*\"?(\\d+)\"?")
                .matcher(body);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    private static String abbreviate(String s) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= 300 ? t : t.substring(0, 300) + "…";
    }

    static JsonNode parseJsonp(String text) {
        String t = text == null ? "" : text.trim();
        int i = t.indexOf('(');
        int j = t.lastIndexOf(')');
        if (i >= 0 && j > i) {
            try { return OM.readTree(t.substring(i + 1, j)); } catch (Exception ignored) { /* fallthrough */ }
        }
        try { return OM.readTree(t); } catch (Exception e) {
            throw new BizException("百度登录接口返回无法解析");
        }
    }

    /** 从会话 CookieManager 里取百度域 Cookie，拼成 Cookie 头 */
    private static String collectCookies(QrSession s) {
        StringBuilder sb = new StringBuilder();
        for (java.net.HttpCookie c : s.cookieManager.getCookieStore().getCookies()) {
            if (c.getName() == null || c.getName().isBlank() || c.getValue() == null || c.getValue().isBlank()) continue;
            String domain = c.getDomain() == null ? "" : c.getDomain().toLowerCase(Locale.ROOT);
            if (!domain.isBlank() && !domain.contains("baidu.com")) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(c.getName()).append('=').append(c.getValue());
        }
        return sb.toString();
    }

    private void cleanupExpired() {
        long now = System.currentTimeMillis();
        sessions.entrySet().removeIf(e -> now - e.getValue().createdAt > SESSION_TTL_MS);
    }
}
