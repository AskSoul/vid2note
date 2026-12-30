package com.vid2note.user;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.user.dto.CookieCardVO;
import com.vid2note.user.dto.CookieCheckVO;
import com.vid2note.user.dto.CookieQrStartVO;
import com.vid2note.user.dto.CookieQrStatusVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cookie管理（2026-11-20）：设置→Cookie管理 卡片数据 + 平台自检 + 扫码登录。
 *
 * 能力矩阵（按平台逐个接入，未接入的能力前端按钮置灰）：
 * - 扫码登录：B站（passport.bilibili.com QR generate/poll 透传，确认响应的 Set-Cookie 即登录态，
 *   提取 name=value 拼成 Cookie 头按 B 站存位落库）。抖音/小红书/知乎等网页扫码通道有签名墙
 *   （a_bogus/x-s 等），YouTube/Google 无 Cookie 扫码通道——均不支持，前端提示用「粘贴导入」。
 * - 自检：B站（GET api.bilibili.com/x/web-interface/nav 带 Cookie，code=-101 即失效）。
 * 其他平台后续按平台逐个实现（自检走各站轻量鉴权接口）。
 */
@Service
public class CookieManageService {

    private static final Logger log = LoggerFactory.getLogger(CookieManageService.class);

    /** 与 user_setting 六个 cookie_enc 存位一一对应（小红书沿用 B 站存位，不在卡片中单列） */
    private static final List<String> PLATFORMS = List.of(
            Platforms.BILIBILI, Platforms.DOUYIN, Platforms.YOUTUBE,
            Platforms.TWITTER, Platforms.INSTAGRAM, Platforms.FACEBOOK);
    private static final Map<String, String> NAMES = Map.of(
            Platforms.BILIBILI, "B站", Platforms.DOUYIN, "抖音", Platforms.YOUTUBE, "YouTube",
            Platforms.TWITTER, "Twitter/X", Platforms.INSTAGRAM, "Instagram", Platforms.FACEBOOK, "Facebook");
    private static final Set<String> QR_SUPPORTED = Set.of(Platforms.BILIBILI);
    private static final Set<String> CHECK_SUPPORTED = Set.of(Platforms.BILIBILI);

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    /** 共享 HTTP 客户端：默认不带 CookieManager（Set-Cookie 只从原始响应头读取，避免自动管理干扰） */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private final SettingsService settingsService;
    private final CookieMetaService metaService;

    public CookieManageService(SettingsService settingsService, CookieMetaService metaService) {
        this.settingsService = settingsService;
        this.metaService = metaService;
    }

    /** 卡片列表（固定六平台顺序） */
    public List<CookieCardVO> list(long userId) {
        UserSetting s = settingsService.loadSetting(userId);
        List<CookieCardVO> out = new ArrayList<>();
        for (String p : PLATFORMS) {
            PlatformCookieMeta m = metaService.find(userId, p);
            // checkOk 三态透传：null=未检查（VO 用 Boolean，误映射成 false 会把「未检查」显示成「已失效」）
            Boolean checkOk = m == null || m.getCheckOk() == null ? null : m.getCheckOk() == 1;
            out.add(new CookieCardVO(p, NAMES.get(p), hasCookie(s, p),
                    m == null ? null : m.getSavedAt(),
                    m == null ? null : m.getExpiresAt(),
                    m == null ? null : m.getExpireNote(),
                    m == null ? null : m.getCheckedAt(),
                    checkOk,
                    m == null ? null : m.getCheckMsg(),
                    QR_SUPPORTED.contains(p), CHECK_SUPPORTED.contains(p)));
        }
        return out;
    }

    /** 编辑有效期/过期提示 */
    public void saveMeta(long userId, String platform, String expiresAt, String expireNote) {
        requirePlatform(platform);
        LocalDateTime exp = null;
        if (expiresAt != null && !expiresAt.isBlank()) {
            try {
                exp = java.time.LocalDate.parse(expiresAt.trim()).atStartOfDay();
            } catch (Exception e) {
                throw new BizException("有效期格式应为 yyyy-MM-dd");
            }
        }
        metaService.updateMeta(userId, platform, exp, expireNote);
    }

    /** 自检：验证已存 Cookie 是否仍有效（当前仅 B站） */
    public CookieCheckVO check(long userId, String platform) {
        requirePlatform(platform);
        if (!CHECK_SUPPORTED.contains(platform)) {
            throw new BizException("该平台暂不支持自动自检");
        }
        String cookie = cookieText(settingsService.loadSetting(userId), platform);
        if (cookie == null || cookie.isBlank()) {
            throw new BizException("尚未保存该平台的 Cookie");
        }
        boolean ok;
        String msg;
        try {
            JsonNode root = getJson("https://api.bilibili.com/x/web-interface/nav",
                    Map.of("Cookie", cookie, "Referer", "https://www.bilibili.com/"));
            int code = root.path("code").asInt(-999);
            if (code == 0) {
                ok = true;
                String uname = root.path("data").path("uname").asText("");
                msg = uname.isEmpty() ? "正常（已登录）" : "正常（已登录：" + uname + "）";
            } else if (code == -101) {
                ok = false;
                msg = "Cookie 已失效（账号未登录），请重新导入或扫码";
            } else {
                ok = false;
                msg = "检查异常 code=" + code + "，" + root.path("message").asText("");
            }
        } catch (Exception e) {
            log.warn("B站 Cookie 自检失败: userId={}", userId, e);
            ok = false;
            msg = "检查请求失败（网络异常），请稍后重试";
        }
        metaService.markChecked(userId, platform, ok, msg);
        return new CookieCheckVO(ok, msg, LocalDateTime.now());
    }

    /** 扫码登录会话创建（当前仅 B站）：返回二维码内容与轮询凭据 */
    public CookieQrStartVO qrStart(long userId, String platform) {
        requirePlatform(platform);
        if (!QR_SUPPORTED.contains(platform)) {
            throw new BizException("该平台暂不支持扫码登录，请使用「粘贴导入」");
        }
        JsonNode root;
        try {
            root = getJson("https://passport.bilibili.com/x/passport-login/web/qrcode/generate", Map.of());
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("B站扫码二维码获取失败: userId={}", userId, e);
            throw new BizException("获取二维码失败（网络异常），请稍后重试");
        }
        if (root.path("code").asInt(-1) != 0) {
            throw new BizException("获取二维码失败：" + root.path("message").asText("未知错误"));
        }
        JsonNode data = root.path("data");
        String ticket = data.path("qrcode_key").asText("");
        String qrContent = data.path("url").asText("");
        if (ticket.isEmpty() || qrContent.isEmpty()) {
            throw new BizException("获取二维码失败：响应缺少必要字段");
        }
        log.info("B站扫码登录会话已创建: userId={}", userId);
        return new CookieQrStartVO(ticket, qrContent, 180);
    }

    /** 扫码登录轮询：状态透传；确认时提取 Set-Cookie 落库（与粘贴导入同一条加密存位）。
     *  坑：B站 poll 顶层 code 恒 0，真正的状态码在 data.code（86101 未扫 / 86090 已扫待确认 / 86038 过期 / 0 确认） */
    public CookieQrStatusVO qrPoll(long userId, String ticket) {
        if (ticket == null || ticket.isBlank()) {
            throw new BizException("缺少扫码会话凭据");
        }
        String url = "https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key="
                + URLEncoder.encode(ticket, StandardCharsets.UTF_8);
        HttpResponse<String> resp;
        try {
            resp = httpGet(url, Map.of());
        } catch (Exception e) {
            log.warn("B站扫码轮询请求失败: userId={}", userId, e);
            return new CookieQrStatusVO("error", "网络请求失败，请稍后重试");
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(resp.body());
        } catch (Exception e) {
            return new CookieQrStatusVO("error", "响应解析失败，请重试");
        }
        if (root.path("code").asInt(-1) != 0) {
            return new CookieQrStatusVO("error", "登录失败：" + root.path("message").asText("未知错误"));
        }
        int code = root.path("data").path("code").asInt(-1);
        if (code == 0) {
            String cookie = extractCookies(resp);
            if (cookie == null || cookie.isBlank()) {
                return new CookieQrStatusVO("error", "登录确认成功但未取到 Cookie，请重试");
            }
            settingsService.saveCookieText(userId, Platforms.BILIBILI, cookie);
            metaService.markSaved(userId, Platforms.BILIBILI);
            String uname = root.path("data").path("uname").asText("");
            log.info("B站扫码登录成功: userId={}, mid={}", userId, root.path("data").path("mid").asLong(-1));
            return new CookieQrStatusVO("confirmed", uname.isEmpty() ? "登录成功，Cookie 已保存" : "登录成功（" + uname + "），Cookie 已保存");
        }
        if (code == 86090) {
            return new CookieQrStatusVO("scanned", "已扫码，请在手机上确认登录");
        }
        if (code == 86101) {
            return new CookieQrStatusVO("waiting", "等待扫码…");
        }
        if (code == 86038) {
            return new CookieQrStatusVO("expired", "二维码已过期，请关闭后重新扫码");
        }
        return new CookieQrStatusVO("error", "登录失败：" + root.path("message").asText("未知错误"));
    }

    public static void requirePlatform(String platform) {
        if (platform == null || !PLATFORMS.contains(platform)) {
            throw new BizException("不支持的平台");
        }
    }

    // ---------- 内部工具 ----------

    private boolean hasCookie(UserSetting s, String platform) {
        return encOf(s, platform) != null;
    }

    private byte[] encOf(UserSetting s, String platform) {
        if (s == null) {
            return null;
        }
        return switch (platform) {
            case Platforms.BILIBILI -> s.getBilibiliCookieEnc();
            case Platforms.DOUYIN -> s.getDouyinCookieEnc();
            case Platforms.YOUTUBE -> s.getYoutubeCookieEnc();
            case Platforms.TWITTER -> s.getTwitterCookieEnc();
            case Platforms.INSTAGRAM -> s.getInstagramCookieEnc();
            case Platforms.FACEBOOK -> s.getFacebookCookieEnc();
            default -> null;
        };
    }

    private String cookieText(UserSetting s, String platform) {
        if (encOf(s, platform) == null) {
            return null;
        }
        return switch (platform) {
            case Platforms.BILIBILI -> settingsService.decryptCookie(s);
            case Platforms.DOUYIN -> settingsService.decryptDouyinCookie(s);
            case Platforms.YOUTUBE -> settingsService.decryptYoutubeCookie(s);
            case Platforms.TWITTER -> settingsService.decryptTwitterCookie(s);
            case Platforms.INSTAGRAM -> settingsService.decryptInstagramCookie(s);
            case Platforms.FACEBOOK -> settingsService.decryptFacebookCookie(s);
            default -> null;
        };
    }

    /** 从响应 Set-Cookie 头提取 name=value 对（B站确认后下发 SESSDATA/bili_jct/DedeUserID 等登录态） */
    static String extractCookies(HttpResponse<String> resp) {
        Map<String, String> pairs = new LinkedHashMap<>();
        for (String raw : resp.headers().allValues("set-cookie")) {
            String pair = raw.split(";", 2)[0].trim();
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = pair.substring(0, eq).trim();
            String value = pair.substring(eq + 1).trim();
            if (!name.matches("[A-Za-z0-9_$]+") || value.isEmpty()) {
                continue;
            }
            pairs.put(name, pair); // 同名后写覆盖先写（B站会刷新 sid 等）
        }
        return String.join("; ", pairs.values());
    }

    private JsonNode getJson(String url, Map<String, String> headers) throws Exception {
        HttpResponse<String> resp = httpGet(url, headers);
        return MAPPER.readTree(resp.body());
    }

    private HttpResponse<String> httpGet(String url, Map<String, String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("User-Agent", UA)
                .GET();
        headers.forEach(b::header);
        HttpResponse<String> resp = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + resp.statusCode());
        }
        return resp;
    }
}
