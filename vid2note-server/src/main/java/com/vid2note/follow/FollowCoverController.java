package com.vid2note.follow;

import com.vid2note.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletResponse;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * 订阅条目封面代理（#86，2026-12-13）。
 *
 * 为什么需要：YouTube 封面域名 `i.ytimg.com` **国内直连不可达**（实测 http=000），走配置的
 * `VID2NOTE_YTDLP_PROXY` 才 200；而浏览器里的 `<img>` 不经过任何代理设置（也不受后端 axios 影响），
 * 于是订阅动态里 YouTube 条目一直是黑块封面——数据（cover URL）明明已经存对了。
 * 2026-12-13 诊断「封面缺失」时只看到「库里 cover 为空」这一层，补完数据后前端仍是黑块，
 * 才定位到这条：必须由**服务端**（它有代理出口）把图取回来再同源下发。
 *
 * 与任务封面代理（/api/tasks/{id}/cover-proxy）的区别：那个端点只代理任务自己登记的封面（按任务 id 取，杜绝 SSRF）。
 * 订阅条目面广、且 `<img>` 带不上 Authorization，所以这里按 **URL + 严格域名白名单**：
 * 只允许 YouTube 官方图片域名、只允许 https、只下发 `image/*`、单张上限 4MB。
 * 白名单域名是公共 CDN，攻击者无法借它访问内网（无需再做 InetAddress 内网判定）。
 *
 * 鉴权：端点本身 permitAll（`<img>` 无法带 token）。泄露面 = 「知道某张 YouTube 公开缩略图的
 * 地址就能看这张图」，而缩略图本来就是公开资源，风险可忽略。
 */
@RestController
@RequestMapping("/api/follow")
public class FollowCoverController {

    private static final Logger log = LoggerFactory.getLogger(FollowCoverController.class);

    /** 允许代理的图片域名（全部为 YouTube 官方 CDN；不含任何第三方域名） */
    static final Set<String> ALLOWED_HOSTS = Set.of(
            "i.ytimg.com",          // 视频缩略图（hqdefault / maxresdefault …）
            "img.youtube.com",      // 老式缩略图域名
            "yt3.googleusercontent.com" // 频道头像（后续头像走代理时复用）
    );

    /** 单张封面/头像上限：正常缩略图几十 KB，4MB 足够且防滥用 */
    private static final long MAX_BYTES = 4L * 1024 * 1024;

    private final AppProperties props;

    public FollowCoverController(AppProperties props) {
        this.props = props;
    }

    /** 该 URL 是否允许代理：https + host 在白名单内 */
    static boolean allows(String url) {
        if (url == null || url.isBlank()) return false;
        try {
            URI uri = URI.create(url.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            String host = uri.getHost();
            if (host == null) return false;
            return ALLOWED_HOSTS.contains(host.toLowerCase(Locale.ROOT));
        } catch (Exception e) { /* Host 解析失败视为非白名单 */
            return false;
        }
    }

    @GetMapping("/cover")
    public void cover(@RequestParam("u") String u, HttpServletResponse response) throws Exception {
        if (!allows(u)) {
            response.setStatus(404);
            return;
        }
        URI uri = URI.create(u.trim());
        java.net.Proxy proxy = java.net.Proxy.NO_PROXY;
        String px = props.getYtdlpProxy();
        if (px != null && !px.isBlank()) {
            try {
                java.net.URI p = java.net.URI.create(px.trim());
                proxy = new java.net.Proxy(java.net.Proxy.Type.HTTP,
                        new java.net.InetSocketAddress(p.getHost(), p.getPort()));
            } catch (Exception e) {
                log.warn("封面代理地址解析失败，直连尝试: {}", e.getMessage());
            }
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) uri.toURL().openConnection(proxy);
            conn.setRequestProperty("Referer", "https://www.youtube.com/");
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36");
            conn.setConnectTimeout(8_000);
            conn.setReadTimeout(15_000);
            conn.setInstanceFollowRedirects(true);
            int status = conn.getResponseCode();
            if (status != 200) {
                response.setStatus(502);
                return;
            }
            String contentType = conn.getContentType();
            if (contentType == null || !contentType.startsWith("image/")) {
                response.setStatus(502);
                return;
            }
            long len = conn.getContentLengthLong();
            if (len > MAX_BYTES) {
                response.setStatus(502);
                return;
            }
            response.setContentType(contentType);
            // 缩略图内容不可变（同一 videoId 的图不会变）：长缓存，减少回源
            response.setHeader("Cache-Control", "public, max-age=604800");
            if (len > 0) response.setContentLengthLong(len);
            long total = 0;
            byte[] buf = new byte[16 * 1024];
            try (InputStream in = conn.getInputStream(); OutputStream out = response.getOutputStream()) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_BYTES) break; // 防御：无 Content-Length 时按实际流量封顶
                    out.write(buf, 0, n);
                }
            }
        } catch (Exception e) {
            log.debug("订阅封面代理失败（{}）：{}", u, e.getMessage());
            if (!response.isCommitted()) response.setStatus(502);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
