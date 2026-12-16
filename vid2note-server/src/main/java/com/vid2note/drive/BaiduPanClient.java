package com.vid2note.drive;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * #87 网盘（2026-12-15）：百度网盘网页版内部接口适配（非官方开放 API）。
 *
 * 口径：
 * - 只服务「自己网盘里的文件」；不碰分享链接（首期不做）。
 * - 列目录 /api/list、取播放直链 /api/filemetas、登录态校验 /api/gettemplatevariable。
 * - 这些接口随百度网页版版本变动，出错时把 errno 翻成人话（未登录 / 文件不存在 / 接口变了）。
 */
@Component
public class BaiduPanClient {

    private static final Logger log = LoggerFactory.getLogger(BaiduPanClient.class);
    private static final ObjectMapper OM = new ObjectMapper();

    /** 网页版 UA（列目录/取 token 用；直链下载另用 pan.baidu.com UA） */
    public static final String WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    /** 百度网盘直链校验 UA：dlink 只认网盘客户端/网页 UA，普通浏览器 UA 可能 403 */
    public static final String DL_UA = "pan.baidu.com";
    public static final String APP_ID = "250528";

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final List<String> VIDEO_EXT = List.of(
            "mp4", "mkv", "avi", "mov", "flv", "webm", "m4v", "ts", "wmv", "rmvb", "rm", "mpg", "mpeg", "3gp", "m2ts");

    /** 列目录结果（dir 为规范化后的绝对路径） */
    public record ListResult(String dir, List<DriveDtos.FileVO> entries) {
    }

    /** 登录态校验：返回 bdstoken（同时说明 Cookie 可用） */
    public String bdstoken(String cookie) {
        String url = "https://pan.baidu.com/api/gettemplatevariable"
                + "?fields=%5B%22bdstoken%22%2C%22token%22%2C%22uk%22%2C%22isdocuser%22%2C%22servertime%22%5D"
                + "&channel=chunlei&web=1&app_id=" + APP_ID + "&clienttype=0";
        JsonNode root = getJson(url, cookie, WEB_UA);
        int errno = root.path("errno").asInt(-999);
        if (errno != 0) {
            log.warn("百度网盘 bdstoken 校验失败: errno={}, body={}", errno, abbreviate(root.toString()));
            throw new BizException("百度网盘登录态无效（errno=" + errno + "），请重新扫码或粘贴 Cookie");
        }
        String token = root.path("result").path("bdstoken").asText("");
        if (token.isBlank()) {
            throw new BizException("百度网盘未返回 bdstoken（接口可能变了），请稍后重试");
        }
        return token;
    }

    /**
     * 用现有 Cookie 访问一次网盘首页并回收 Set-Cookie，返回合并后的 Cookie 字符串。
     *
     * 为什么需要：Passport 登录/预热拿到的 Cookie 不是永久静态的——`PANPSC` 等会随网盘会话轮换；
     * 浏览器每次请求都会把 Set-Cookie 写回 jar，后端如果只存一份静态字符串，过一段时间就失效
     * （2026-12-15 线上实测约 10 分钟后 bdstoken errno=-6）。这里模拟浏览器把轮换结果捞回来，
     * 由 DriveService 回写加密存库。
     */
    public String refreshPanCookies(String cookie) {
        if (cookie == null || cookie.isBlank()) return cookie;
        try {
            CookieManager cm = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
            URI pan = URI.create("https://pan.baidu.com/");
            for (String part : cookie.split(";")) {
                String p = part.trim();
                int eq = p.indexOf('=');
                if (eq <= 0) continue;
                String name = p.substring(0, eq).trim();
                String value = p.substring(eq + 1).trim();
                if (!name.matches("[A-Za-z0-9_$]+") || value.isEmpty()) continue;
                HttpCookie hc = new HttpCookie(name, value);
                hc.setDomain("pan.baidu.com");
                hc.setPath("/");
                try {
                    cm.getCookieStore().add(pan, hc);
                } catch (Exception ignored) {
                    /* 单条 Cookie 不合法就跳过 */
                }
            }
            HttpClient c = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(8))
                    .cookieHandler(cm)
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();
            HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create("https://pan.baidu.com/disk/main"))
                    .timeout(Duration.ofSeconds(15))
                    .header("User-Agent", WEB_UA)
                    .header("Referer", "https://pan.baidu.com/")
                    .header("Accept", "*/*")
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) {
                // 实测 /disk/main 在 Java HttpClient 下常回 405，但 Set-Cookie 仍会下发，不影响回收
                log.debug("百度网盘 Cookie 预热返回 HTTP {}", r.statusCode());
            }
            StringBuilder sb = new StringBuilder();
            java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
            for (HttpCookie hc : cm.getCookieStore().getCookies()) {
                if (hc.getName() == null || hc.getName().isBlank()
                        || hc.getValue() == null || hc.getValue().isBlank()) continue;
                String pair = hc.getName() + '=' + hc.getValue();
                if (!seen.add(pair)) continue; // 同名同值去重（种子 Cookie + Set-Cookie 会重复）
                if (sb.length() > 0) sb.append("; ");
                sb.append(pair);
            }
            String out = sb.toString();
            return out.isBlank() ? cookie : out;
        } catch (Exception e) {
            log.warn("百度网盘 Cookie 预热失败: {}", e.getMessage());
            return cookie;
        }
    }

    /** 列目录：只取第一页（1000 条）；文件夹在前、同类按名称排序 */
    public ListResult list(String cookie, String bdstoken, String dir) {
        String d = normalizeDir(dir);
        String url = "https://pan.baidu.com/api/list?order=name&desc=0&showempty=0&web=1&page=1&num=1000"
                + "&dir=" + enc(d)
                + "&t=" + System.currentTimeMillis()
                + "&channel=chunlei&app_id=" + APP_ID + "&bdstoken=" + enc(bdstoken)
                + "&logid=" + enc(buildLogId());
        JsonNode root = getJson(url, cookie, WEB_UA);
        int errno = root.path("errno").asInt(-999);
        if (errno == -6 || errno == 2) {
            throw new BizException("百度网盘登录已失效，请重新登录");
        }
        if (errno != 0) {
            throw new BizException("读取网盘目录失败（errno=" + errno + "）：" + root.path("error_msg").asText(""));
        }
        List<DriveDtos.FileVO> out = new ArrayList<>();
        for (JsonNode n : root.path("list")) {
            String name = n.path("server_filename").asText("");
            String path = n.path("path").asText("");
            if (name.isBlank() || path.isBlank()) continue;
            boolean isDir = n.path("isdir").asInt(0) == 1;
            boolean isVideo = !isDir && (n.path("category").asInt(-1) == 1 || isVideoName(name));
            long size = n.path("size").asLong(0);
            JsonNode mt = n.path("server_mtime");
            Long mtime = mt.isNumber() && mt.asLong() > 0 ? mt.asLong() : null;
            // thumbs 在部分条目里有：url1 是最小图，url3 大图；没有就前端显示图标
            String thumb = null;
            JsonNode th = n.path("thumbs");
            if (th.isObject()) {
                for (String k : List.of("url3", "url2", "url1")) {
                    String t = th.path(k).asText("");
                    if (!t.isBlank()) { thumb = t; break; }
                }
            }
            out.add(new DriveDtos.FileVO(name, path, isDir, isVideo, size, mtime, thumb, null, null, null));
        }
        out.sort(Comparator.comparing(DriveDtos.FileVO::isDir).reversed()
                .thenComparing(f -> f.name().toLowerCase(Locale.ROOT)));
        return new ListResult(d, out);
    }

    /** 取播放直链：dlink 有时效（分钟~小时级），调用方负责缓存与失效重取 */
    public String dlink(String cookie, String bdstoken, String path) {
        String target = "%5B%22" + enc(path) + "%22%5D"; // ["path"] 的 URL 编码（[] 与引号必须转义）
        String url = "https://pan.baidu.com/api/filemetas?target=" + target
                + "&dlink=1&web=5&app_id=" + APP_ID + "&channel=chunlei&clienttype=0&bdstoken=" + enc(bdstoken);
        JsonNode root = getJson(url, cookie, WEB_UA);
        int errno = root.path("errno").asInt(-999);
        if (errno == -6 || errno == 2) {
            throw new BizException("百度网盘登录已失效，请重新登录");
        }
        if (errno != 0) {
            throw new BizException("获取播放地址失败（errno=" + errno + "）：" + root.path("error_msg").asText(""));
        }
        JsonNode info = root.path("info");
        if (info.isArray() && info.size() > 0) {
            String link = info.get(0).path("dlink").asText("");
            if (!link.isBlank()) return link;
        }
        throw new BizException("获取播放地址失败：该文件可能过大、是会员专属或已被删除");
    }

    /** 直链拉流（流式代理用）：返回原始响应，调用方负责转发 Range/状态码 */
    public HttpResponse<java.io.InputStream> openStream(String cookie, String dlink, String range) throws Exception {
        return openStream(cookie, dlink, range, Duration.ofSeconds(60));
    }

    /** 直链拉流（带超时；整份下载用长超时，避免大文件在 60s 被掐断） */
    public HttpResponse<java.io.InputStream> openStream(String cookie, String dlink, String range, Duration timeout)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(dlink))
                .timeout(timeout)
                .header("User-Agent", DL_UA)
                .header("Referer", "https://pan.baidu.com/")
                .header("Accept-Encoding", "identity")
                .GET();
        if (cookie != null && !cookie.isBlank()) b.header("Cookie", cookie);
        if (range != null && !range.isBlank()) b.header("Range", range);
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    // ---------- 内部 ----------

    private static String abbreviate(String s) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= 300 ? t : t.substring(0, 300) + "…";
    }

    private JsonNode getJson(String url, String cookie, String ua) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("User-Agent", ua)
                    .header("Referer", "https://pan.baidu.com/disk/main")
                    .GET();
            if (cookie != null && !cookie.isBlank()) b.header("Cookie", cookie);
            HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) {
                throw new BizException("百度网盘接口返回 HTTP " + r.statusCode() + "，请稍后重试");
            }
            return OM.readTree(r.body());
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("百度网盘接口请求失败: {}", e.getMessage());
            throw new BizException("百度网盘请求失败（网络异常），请稍后重试");
        }
    }

    public static String normalizeDir(String dir) {
        if (dir == null || dir.isBlank()) return "/";
        String d = dir.trim().replace('\\', '/').replaceAll("/{2,}", "/");
        if (!d.startsWith("/")) d = "/" + d;
        while (d.length() > 1 && d.endsWith("/")) d = d.substring(0, d.length() - 1);
        return d;
    }

    public static String parentOf(String dir) {
        String d = normalizeDir(dir);
        if ("/".equals(d)) return null;
        int i = d.lastIndexOf('/');
        return i <= 0 ? "/" : d.substring(0, i);
    }

    public static String extOf(String name) {
        if (name == null) return "";
        int i = name.lastIndexOf('.');
        return i < 0 || i == name.length() - 1 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean isVideoName(String name) {
        return VIDEO_EXT.contains(extOf(name));
    }

    public static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** 网盘视频网页链接（任务 sourceUrl / 前端网页版跳转同构） */
    public static String webUrl(String path) {
        return "https://pan.baidu.com/pfile/video?path=" + enc(path)
                + "&theme=light&view_from=personal_file&from=home";
    }

    /** 从网盘视频网页链接反解文件路径（任务 sourceUrl → 文件路径） */
    public static String pathOfUrl(String sourceUrl) {
        try {
            java.net.URI u = java.net.URI.create(sourceUrl);
            String q = u.getRawQuery();
            if (q != null) {
                for (String kv : q.split("&")) {
                    if (kv.startsWith("path=")) {
                        return java.net.URLDecoder.decode(kv.substring(5), StandardCharsets.UTF_8);
                    }
                }
            }
        } catch (Exception ignored) {
            /* fallthrough */
        }
        return null;
    }

    private static String buildLogId() {
        // 网页版格式：32 位十六进制 + 时间戳；不校验内容，给个稳定随机即可
        return java.util.UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT);
    }
}
