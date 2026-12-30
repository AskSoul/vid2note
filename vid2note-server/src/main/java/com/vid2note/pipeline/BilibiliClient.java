package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * B 站原生接口客户端（2026-10）：
 * B 站风控升级后，yt-dlp 会话先访问网页，B 站下发的机器 Cookie（buvid3/b_nut）随 playurl 一起回传，
 * 会被判定为机器人并返回 v_voucher 质询（code=0 但 data 里没有任何流），任务下载与在线播放全挂
 * （实测容器内必现，yt-dlp 2026.08.19 最新版也未适配）。而不带 Cookie 的裸请求或带真实用户 Cookie 均正常。
 * 故对 B 站改走原生接口（与 DouyinClient 同模式，调用方在失败时回退 yt-dlp）：
 *   元数据 x/web-interface/view、流/音频 x/player/playurl（DASH，游客 try_look=1）、字幕 x/player/wbi/v2。
 * 游客实测可取 1080p AVC 视频轨 + 192k 音频轨（CDN 带 Referer/UA 即可下载）；配用户 Cookie 原样透传。
 * WAF 韧性（2026-10-13 实测）：WAF 对特定指纹组合按路径回 412（如 view+桌面UA+Referer、Java 默认 Accept 头），
 * 命中数次还会升级 IP 级临时封禁（数小时自愈）——api 请求统一显式 Accept 头 + 头部画像轮换重试，
 * view 挂时回退 pagelist 接口（分 P cid/时长/标题够用，仅缺封面）。
 */
@Service
public class BilibiliClient {

    private static final Logger log = LoggerFactory.getLogger(BilibiliClient.class);

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    private static final String UA_MOBILE =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1";
    private static final String REFERER = "https://www.bilibili.com/";
    /** B 站 WAF 对 Java HttpURLConnection 的默认 Accept 头（text/html, image/gif…）直接回 412，必须显式覆盖 */
    private static final String ACCEPT = "application/json, text/plain, */*";
    /** 头部画像：WAF 对 UA/Referer 组合有按路径的 412 规则，412/403 时按序轮换重试 */
    private static final String[][] HEADER_PROFILES = {
            {UA, REFERER},
            {UA, null},
            {UA_MOBILE, REFERER},
    };
    private static final String VIEW_URL = "https://api.bilibili.com/x/web-interface/view?";
    /** UP 主信息（#47 关注创作者：粘贴主页 UID 时补昵称/头像，2026-12-05-6）。
     *  用 x/web-interface/card 而非 x/space/acc/info —— 后者风控极严，实测直接返回
     *  -799「请求过于频繁」（即使只调一次）；card 接口宽松得多且返回同样的 name/face。 */
    private static final String SPACE_INFO_URL = "https://api.bilibili.com/x/web-interface/card?mid=";
    private static final String PAGELIST_URL = "https://api.bilibili.com/x/player/pagelist?bvid=";
    private static final String PLAY_URL = "https://api.bilibili.com/x/player/playurl?";
    private static final String PLAYER_V2_URL = "https://api.bilibili.com/x/player/wbi/v2?";
    /** 单文件音频下载尝试次数（首下 + Range 续传）：1 小时视频≈30MB，长连接易被 CDN 中途掐断 */
    private static final int DOWNLOAD_ATTEMPTS = 3;

    private static final Pattern BV_ID = Pattern.compile("/video/(BV[0-9A-Za-z]{10})");
    private static final Pattern AV_ID = Pattern.compile("/video/av(\\d+)");
    private static final Pattern PAGE_PARAM = Pattern.compile("[?&]p=(\\d+)");
    /** B 站付费课程（cheese）：单集 ep / 整季 ss（2026-11-12 实测：单集全链路走 yt-dlp+用户 Cookie 可用） */
    private static final Pattern CHEESE_EP = Pattern.compile("/cheese/play/ep(\\d+)");
    private static final Pattern CHEESE_SS = Pattern.compile("/cheese/play/ss(\\d+)");

    /** 整季课程链接（一门课的多集列表）：不能作为单任务处理——建任务即拦截引导用单集链接 */
    public static boolean isCheeseSeason(String url) {
        return url != null && CHEESE_SS.matcher(url).find();
    }

    /** B 站课程单集链接（付费流需用户 Cookie，yt-dlp 回退链路处理） */
    public static boolean isCheeseEpisode(String url) {
        return url != null && CHEESE_EP.matcher(url).find();
    }

    private final YtDlpClient ytDlp;
    private final ObjectMapper om;

    public BilibiliClient(YtDlpClient ytDlp, ObjectMapper om) {
        this.ytDlp = ytDlp;
        this.om = om;
    }

    /** 视频元数据 + 目标分 P 的 cid */
    /** #60（2026-12-04）：补 authorName/authorId（owner.mid）/publishEpoch（pubdate）/desc 视频信息 */
    public record BiliMeta(long aid, String bvid, long cid, String title, Double duration, String cover,
                           String authorName, String authorId, Long publishEpoch, String desc) {
    }

    private record VidRef(String bvid, Long aid, int page) {
    }

    private record SubtitleTrack(String lan, String url) {
    }

    // ================= 链接解析 =================

    /** 从链接提取 BV/av 号与分 P（b23.tv 短链先展开） */
    private VidRef parseUrl(String url) {
        String expanded = ytDlp.resolveUrl(url);
        // 课程链接原生接口不支持，由调用方回退 yt-dlp（带用户 Cookie 时付费内容可用）：
        // 整季 ss 抛明确引导文案（调用方拦截不回退），单集 ep 抛中性文案走回退
        if (CHEESE_SS.matcher(expanded).find()) {
            throw new BizException(CHEESE_SEASON_MSG);
        }
        if (CHEESE_EP.matcher(expanded).find()) {
            throw new BizException("B 站课程单集由 yt-dlp 链路处理");
        }
        Matcher bv = BV_ID.matcher(expanded);
        if (bv.find()) {
            return new VidRef(bv.group(1), null, pageOf(expanded));
        }
        Matcher av = AV_ID.matcher(expanded);
        if (av.find()) {
            return new VidRef(null, Long.parseLong(av.group(1)), pageOf(expanded));
        }
        throw new BizException("无法从链接中识别 B 站视频 ID（番剧暂不支持在线提取；课程请使用单集链接）");
    }

    /** 整季课程链接的用户引导文案（建任务拦截/播放失败共用） */
    public static final String CHEESE_SEASON_MSG =
            "这是 B 站整门课程链接（包含多集），单次只能处理一集。"
                    + "请打开课程页，点击想学的那一集，复制地址栏链接（…/cheese/play/ep…）后重新创建";

    private static int pageOf(String url) {
        Matcher m = PAGE_PARAM.matcher(url);
        return m.find() ? Math.max(1, Integer.parseInt(m.group(1))) : 1;
    }

    // ================= 元数据 =================

    /** 元数据：优先 view 接口（标题/封面/时长），WAF 拦截时回退 pagelist（cid/时长/分 P 标题，缺封面） */
    public BiliMeta meta(String url, String cookie) {
        VidRef ref = parseUrl(url);
        try {
            return metaFromView(ref, cookie);
        } catch (BizException e) {
            log.info("B 站 view 接口未取到元数据，回退 pagelist: {}", e.getMessage());
            return metaFromPagelist(ref, cookie);
        }
    }

    private BiliMeta metaFromView(VidRef ref, String cookie) {
        JsonNode data = apiGet(VIEW_URL + (ref.bvid() != null ? "bvid=" + ref.bvid() : "aid=" + ref.aid()),
                cookie, "视频信息");
        long aid = data.path("aid").asLong(ref.aid() == null ? 0 : ref.aid());
        String bvid = data.path("bvid").asText(ref.bvid());
        long cid = data.path("cid").asLong();
        String title = data.path("title").asText(null);
        Double duration = data.path("duration").asDouble(0) > 0 ? data.path("duration").asDouble() : null;
        String cover = data.path("pic").asText(null);
        int page = ref.page();
        if (page > 1) {
            JsonNode pages = data.path("pages");
            if (!pages.isArray() || pages.size() < page) {
                throw new BizException("分 P 不存在（共 " + pages.size() + "P）");
            }
            JsonNode pg = pages.get(page - 1);
            cid = pg.path("cid").asLong(cid);
            double pd = pg.path("duration").asDouble(0);
            if (pd > 0) {
                duration = pd;
            }
            String part = pg.path("part").asText("");
            title = title + " P" + page + (part.isBlank() ? "" : " " + part);
        }
        // #60：owner.mid/name、pubdate、desc
        JsonNode owner = data.path("owner");
        String authorName = owner.path("name").asText(null);
        String authorId = owner.hasNonNull("mid") ? owner.path("mid").asText() : null;
        Long publishEpoch = data.hasNonNull("pubdate") ? data.get("pubdate").asLong() : null;
        String desc = data.path("desc").asText(null);
        return new BiliMeta(aid, bvid, cid, title, duration, cover, authorName, authorId, publishEpoch, desc);
    }

    /** pagelist 兜底：分 P 列表含 cid/part/duration；仅支持 BV 号，无封面与完整标题 */
    private BiliMeta metaFromPagelist(VidRef ref, String cookie) {
        if (ref.bvid() == null) {
            throw new BizException("视频信息获取失败");
        }
        JsonNode pages = apiGet(PAGELIST_URL + ref.bvid(), cookie, "视频信息");
        if (!pages.isArray() || pages.isEmpty()) {
            throw new BizException("视频不存在或已删除");
        }
        if (pages.size() < ref.page()) {
            throw new BizException("分 P 不存在（共 " + pages.size() + "P）");
        }
        JsonNode pg = pages.get(ref.page() - 1);
        String part = pg.path("part").asText("");
        Double duration = pg.path("duration").asDouble(0) > 0 ? pg.path("duration").asDouble() : null;
        String title = ref.page() > 1
                ? "P" + ref.page() + (part.isBlank() ? "" : " " + part)
                : (part.isBlank() ? ref.bvid() : part);
        return new BiliMeta(0, ref.bvid(), pg.path("cid").asLong(), title, duration, null, null, null, null, null);
    }

    /** 元数据探测（预解析用），与 YtDlpClient.ProbeResult 对齐 */
    public YtDlpClient.ProbeResult probe(String url, String cookie) {
        BiliMeta m = meta(url, cookie);
        return new YtDlpClient.ProbeResult(m.title(), m.duration(), m.cover(), "bilibili_api", null,
                m.authorName(), m.authorId(), m.publishEpoch(), null, m.desc()); // B 站无 license 概念
    }

    /**
     * 按 BV 号直接查视频详情（#47 2026-12-05-11：订阅收件箱补标题/封面/时长）。
     * 与 {@link #meta} 的区别：不走 URL 解析、不回退 pagelist，只查 view 接口，
     * 供「批量补详情」对一堆 flat 条目逐条轻量调用。失败返回 null（不抛异常，补详情是尽力而为）。
     */
    public BiliMeta detailsByBvid(String bvid, String cookie) {
        try {
            JsonNode data = apiGet(VIEW_URL + "bvid=" + bvid, cookie, "视频详情");
            String title = data.path("title").asText(null);
            Double duration = data.path("duration").asDouble(0) > 0 ? data.path("duration").asDouble() : null;
            String cover = data.path("pic").asText(null);
            long aid = data.path("aid").asLong(0);
            long cid = data.path("cid").asLong(0);
            JsonNode owner = data.path("owner");
            return new BiliMeta(aid, bvid, cid, title, duration, cover,
                    owner.path("name").asText(null), owner.hasNonNull("mid") ? owner.path("mid").asText() : null,
                    data.hasNonNull("pubdate") ? data.path("pubdate").asLong() * 1000 : null,
                    data.path("desc").asText(null));
        } catch (Exception e) {
            log.debug("B站视频详情获取失败（bvid={}）：{}", bvid, e.getMessage());
            return null;
        }
    }

    /** UP 主昵称/头像（#47 关注：粘贴 space 主页 UID 时补全名称，2026-12-05-6）。
     *  失败返回 null（关注本身不依赖名称，拿不到就让用户自己填）。 */
    public record SpaceInfo(String name, String face) {
    }

    /**
     * 视频是否已不存在（2026-12-06 用户需求「已处理的动态里被删掉的视频，记录也应该删掉」）。
     *
     * B站 view 接口对已删除/不可见视频返回 **code=-404（"啥都木有"）**，
     * 实测生效（BV1zz411c7zz → -404）。判定必须窄：
     *  · 只有明确的 -404/62002（视频不可见）才算「已删除」；
     *  · 风控（412/403/网络错误）**绝不能**误删用户记录——一律返回 false（保留）。
     *
     * @return true=确认平台侧已删除；false=仍存在或无法判定（宁可不删）
     */
    public boolean isVideoGone(String bvid, String cookie) {
        try {
            JsonNode root = jsonGet(VIEW_URL + "bvid=" + bvid, cookie, 0);
            int code = root.path("code").asInt(-1);
            // -404 什么都有没有 = 已删除/审核不可见；62002 = 稿件不可见
            return code == -404 || code == 62002;
        } catch (Exception e) {
            log.debug("B站 视频存在性判定失败（bvid={}，按仍存在处理）：{}", bvid, e.getMessage());
            return false;
        }
    }

    public SpaceInfo spaceInfo(String uid, String cookie) {
        try {
            JsonNode data = apiGet(SPACE_INFO_URL + uid, cookie, "UP主信息");
            // card 接口的字段在 data.card.{name,face}；老/其他接口在 data 顶层，两处都兼容
            JsonNode card = data.has("card") ? data.path("card") : data;
            String name = card.path("name").asText(null);
            String face = card.path("face").asText(null);
            return new SpaceInfo(name, face);
        } catch (Exception e) {
            log.warn("B站 UP主信息获取失败（uid={}）：{}", uid, e.getMessage());
            return null;
        }
    }

    // ================= 音频下载 =================

    /**
     * 下载最优音频轨（DASH audio 最高码率，游客即含 192k）到 outDir/source.m4a。
     * 无 DASH 的老视频回退 durl 单段直链（source.mp4，交给抽轨步骤）；多段 flv 抛异常走 yt-dlp 回退。
     */
    public void downloadAudio(String url, Path outDir, String cookie,
                              YtDlpClient.DownloadProgress progress, AtomicBoolean cancel) {
        JsonNode data = playInfo(url, cookie);
        JsonNode best = null;
        long total = 0;
        double bestBandwidth = -1;
        for (JsonNode a : data.path("dash").path("audio")) {
            String u = a.path("baseUrl").asText("");
            double bw = a.path("bandwidth").asDouble(0);
            if (u.isEmpty() || bw <= bestBandwidth) {
                continue;
            }
            bestBandwidth = bw;
            best = a;
            total = a.path("size").asLong(0);
        }
        String ext = "m4a";
        List<String> candidates = new ArrayList<>();
        if (best != null) {
            // 主链 + 备用链都作候选（2026-11-14：playurl 会把最优轨的 baseUrl 下发到 mcdn P2P 节点，
            // 稳定主站反而在 backupUrl——只取 baseUrl 时断流重试仍撞同一个坏节点）
            candidates.add(best.path("baseUrl").asText(""));
            for (JsonNode b : best.path("backupUrl")) {
                candidates.add(b.asText(""));
            }
        } else {
            JsonNode durl = data.path("durl");
            if (durl.isArray() && durl.size() == 1) {
                candidates.add(durl.get(0).path("url").asText(null));
                for (JsonNode b : durl.get(0).path("backup_url")) {
                    candidates.add(b.asText(""));
                }
                total = durl.get(0).path("size").asLong(0);
                ext = "mp4";
            }
        }
        candidates.removeIf(u -> u == null || u.isBlank());
        if (candidates.isEmpty()) {
            throw new BizException("接口未返回可用音频流");
        }
        Path out = outDir.resolve("source." + ext);
        try {
            downloadToFile(candidates, out, cookie, total, progress, cancel);
        } catch (BizException e) {
            if (!"TASK_CANCELLED".equals(e.getMessage())) {
                try {
                    Files.deleteIfExists(out); // 半截文件不能留给后续步骤误认为完整源
                } catch (IOException ignored) {
                }
            }
            throw e;
        }
    }

    /**
     * 多候选直链下载：主链 + 备用链轮换，每条链内做完整性校验与 Range 续传。
     * 必须校验字节数：B 站 CDN 在抖动链路上会中途断流，HttpURLConnection 对定长响应可能直接返回 EOF
     * 而不抛异常（2026-11-14 实测：56 分钟任务只落了 1.36MB/30MB，moov 头仍写着完整时长，
     * 下游抽出 144s 音轨、字幕只覆盖前 2 分半）。补不齐抛异常交给 yt-dlp 回退。
     */
    private void downloadToFile(List<String> candidates, Path out, String cookie, long total,
                                YtDlpClient.DownloadProgress progress, AtomicBoolean cancel) {
        doDownloadToFile(candidates, out, cookie, total, progress, cancel);
    }

    /** 单 URL 入口（兼容旧调用与单测），见 {@link #doDownloadToFile(List, Path, String, long, DownloadProgress, AtomicBoolean)} */
    void doDownloadToFile(String cdnUrl, Path out, String cookie, long total,
                          YtDlpClient.DownloadProgress progress, AtomicBoolean cancel) {
        doDownloadToFile(List.of(cdnUrl), out, cookie, total, progress, cancel);
    }

    /** 包内可见便于单测（断流续传/不完整拒绝），生产入口见 {@link #downloadToFile} */
    void doDownloadToFile(List<String> candidates, Path out, String cookie, long total,
                          YtDlpClient.DownloadProgress progress, AtomicBoolean cancel) {
        long expected = total;   // <=0 表示未知长度（读到 EOF 即视为完成）
        long written = 0;
        for (String cdnUrl : stableHostsFirst(candidates)) {
            for (int attempt = 1; attempt <= DOWNLOAD_ATTEMPTS; attempt++) {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) URI.create(cdnUrl).toURL().openConnection();
                    conn.setRequestProperty("User-Agent", UA);
                    conn.setRequestProperty("Referer", REFERER);
                    conn.setRequestProperty("Accept", ACCEPT);
                    if (cookie != null && !cookie.isBlank()) {
                        conn.setRequestProperty("Cookie", cookie);
                    }
                    if (written > 0) {
                        conn.setRequestProperty("Range", "bytes=" + written + "-");
                    }
                    conn.setConnectTimeout(10_000);
                    conn.setReadTimeout(30_000);
                    conn.setInstanceFollowRedirects(true);
                    int code = conn.getResponseCode();
                    if (code == 200 && written > 0) {
                        written = 0;   // CDN 忽略 Range：只能从头重下（下面用 TRUNCATE 打开）
                    } else if (code != 200 && code != 206) {
                        // 本条链路被拒（412/403 等）：换下一条备用链，不整体失败
                        throw new IOException("HTTP " + code);
                    }
                    if (code == 206) {
                        long full = contentRangeTotal(conn.getHeaderField("Content-Range"));
                        if (full > 0) {
                            expected = full;
                        }
                    } else if (conn.getContentLengthLong() > 0) {
                        expected = conn.getContentLengthLong();
                    }
                    try (InputStream in = conn.getInputStream();
                         OutputStream os = written > 0
                                 ? Files.newOutputStream(out, StandardOpenOption.APPEND)
                                 : Files.newOutputStream(out, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                        byte[] buf = new byte[64 * 1024];
                        int lastPct = -1;
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            if (cancel != null && cancel.get()) {
                                throw new BizException("TASK_CANCELLED");
                            }
                            os.write(buf, 0, n);
                            written += n;
                            if (progress != null && expected > 0) {
                                int pct = (int) Math.min(99, written * 100 / expected);
                                if (pct != lastPct) {
                                    lastPct = pct;
                                    progress.onProgress(pct);
                                }
                            }
                        }
                    }
                } catch (BizException e) {
                    throw e;
                } catch (IOException e) {
                    if (attempt < DOWNLOAD_ATTEMPTS && (expected <= 0 || written < expected)) {
                        log.warn("B 站音频下载中断，准备续传: written={}, expected={}, attempt={}, reason={}",
                                written, expected, attempt, e.getMessage());
                        sleepQuietly();
                        continue;
                    }
                    // 本条链路耗尽：换下一条备用链继续（written 保留，新链以 Range 接力）
                    log.warn("B 站音频下载链路失败，换备用链: url={}, written={}, expected={}, reason={}",
                            hostOf(cdnUrl), written, expected, e.getMessage());
                    break;
                } finally {
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
                if (expected <= 0 || written >= expected) {
                    return;
                }
                log.warn("B 站音频下载不完整（{}/{} 字节），续传第 {}/{} 次", written, expected, attempt, DOWNLOAD_ATTEMPTS);
                sleepQuietly();
            }
        }
        // 全部链路耗尽仍未完成：明确报「不完整」交给上层的 yt-dlp 回退，绝不静默产出半截文件
        if (expected > 0) {
            throw new BizException("音频下载不完整（" + written + "/" + expected + " 字节），请重试任务");
        }
        throw new BizException("音频下载网络异常，请重试任务");
    }

    /** 稳定主站排前、mcdn P2P 节点排后（2026-11-14 实测 mcdn 节点极易断流），组内保持接口下发顺序 */
    static List<String> stableHostsFirst(List<String> candidates) {
        List<String> stable = new ArrayList<>();
        List<String> p2p = new ArrayList<>();
        for (String u : candidates) {
            if (u != null && u.contains(".mcdn.")) {
                p2p.add(u);
            } else if (u != null && !u.isBlank()) {
                stable.add(u);
            }
        }
        List<String> all = new ArrayList<>(stable);
        all.addAll(p2p);
        return all;
    }

    private static String hostOf(String url) {
        try {
            return URI.create(url).getHost();
        } catch (Exception e) { log.debug("解析视频 URL Host 失败: {}", e.getClass().getSimpleName());
            return "?";
        }
    }

    /** Content-Range: bytes 20000000-20001000/30022519 → 30022519（取不到返回 0） */
    private static long contentRangeTotal(String header) {
        if (header == null) {
            return 0;
        }
        int slash = header.lastIndexOf('/');
        if (slash < 0 || slash == header.length() - 1) {
            return 0;
        }
        try {
            return Long.parseLong(header.substring(slash + 1).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void sleepQuietly() {
        try {
            Thread.sleep(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ================= 在线播放流 =================

    /**
     * 在线播放流直链：H.264（avc）≤maxHeight 的最高清晰度视频轨（无声，音频由已下载的本地音轨承担）。
     * 无 avc 满足时回退任意编解码同档，再回退超档最低档。
     */
    public YtDlpClient.StreamCandidates resolveStream(String url, String cookie, int maxHeight) {
        // maxHeight<=0 = 原画（无高度上限，2026-11-13）；belowLimit 的「全超档取最低」兜底仍按 0 语义不动
        int cap = maxHeight > 0 ? maxHeight : Integer.MAX_VALUE;
        JsonNode video = playInfo(url, cookie).path("dash").path("video");
        JsonNode best = pick(video, cap, true, false);
        if (best == null) {
            best = pick(video, cap, false, false);
        }
        if (best == null) {
            best = pick(video, 0, false, true);
        }
        if (best == null) {
            throw new BizException("接口未返回可用视频轨");
        }
        return new YtDlpClient.StreamCandidates(best.path("baseUrl").asText(), null);
    }

    /** 按条件挑视频轨：avcOnly 限定 H.264；belowLimit 限定高度≤maxHeight，否则取最低高度兜底 */
    private static JsonNode pick(JsonNode video, int maxHeight, boolean avcOnly, boolean belowLimit) {
        JsonNode best = null;
        int bestH = -1;
        for (JsonNode v : video) {
            String codecs = v.path("codecs").asText("").toLowerCase(Locale.ROOT);
            String u = v.path("baseUrl").asText("");
            int h = v.path("height").asInt(0);
            if (u.isEmpty() || (avcOnly && !codecs.startsWith("avc"))) {
                continue;
            }
            if (belowLimit ? (best == null || h < bestH) : h <= maxHeight && h > bestH) {
                best = v;
                bestH = h;
            }
        }
        return best;
    }

    // ================= 字幕 =================

    /**
     * 字幕探测（默认 auto 偏好）：人工字幕优先于 AI 字幕，zh > en > 其他。
     * 无字幕轨（B 站 CC 字幕覆盖率很低）或接口失败由调用方回退语音转写。
     * language=实际选中的轨语言（2026-11-16 修复：此前硬编码 "zh"，与 bestLang 脱节）。
     */
    public YtDlpClient.CaptionProbe probeCaptions(String url, String cookie) {
        return probeCaptions(url, cookie, null);
    }

    /**
     * 字幕探测（带语言偏好，2026-11-16 B 站英文素材选轨修复）：
     * bias=null/''/zh/auto：维持原顺序（zh > en > 其他，AI 字幕降权）——个人任务零回归；
     * bias=en：人工 en > AI en，**无 en 轨返回 bestLang=null**（绝不用 zh 轨当英文原文，调用方走语音转写）。
     * language=实际选中的轨语言（bestLang 的别名，无轨为 null）。
     */
    public YtDlpClient.CaptionProbe probeCaptions(String url, String cookie, String bias) {
        BiliMeta m = meta(url, cookie);
        List<SubtitleTrack> tracks = listSubtitles(m, cookie);
        String enBias = "en".equalsIgnoreCase(bias) ? "en" : null;
        String best = null;
        double bestScore = Double.MAX_VALUE;
        boolean bestAuto = false;
        for (SubtitleTrack s : tracks) {
            Double score = captionScore(s.lan(), enBias);
            if (score == null) {
                continue;
            }
            if (best == null || score < bestScore) {
                bestScore = score;
                best = s.lan();
                bestAuto = s.lan().toLowerCase(Locale.ROOT).startsWith("ai");
            }
        }
        if (log.isDebugEnabled()) {
            log.debug("B站字幕轨探测: bvid={}, bias={}, tracks={}, best={}", m.bvid(), enBias == null ? "auto" : enBias,
                    tracks.stream().map(SubtitleTrack::lan).toList(), best);
        }
        return new YtDlpClient.CaptionProbe(m.title(), m.duration(), m.cover(), best, best, bestAuto);
    }

    /** 全部字幕轨语言清单（探测/甄别用） */
    public List<String> listSubtitleTracks(String url, String cookie) {
        return listSubtitles(meta(url, cookie), cookie).stream().map(SubtitleTrack::lan).toList();
    }

    /**
     * 字幕轨道打分（越小越优）：AI 字幕 +2；auto 偏好 zh +0 / en +0.5 / 其他 +1；
     * en 偏好：非 en 轨返回 null（直接排除），人工 en 0 / AI en +2（无 en 轨时 bestLang 保持 null）。
     */
    static Double captionScore(String lan, String enBias) {
        String l = lan.toLowerCase(Locale.ROOT);
        boolean auto = l.startsWith("ai");
        double score = auto ? 2 : 0;
        if (enBias != null) {
            // contains 与 auto 口径一致（ai-en/zh-Hans 形态都认），startsWith 会把 ai-en 轨误排除
            if (!l.contains("en")) {
                return null;
            }
            return score;
        }
        if (l.contains("zh")) {
            return score;
        }
        return l.startsWith("en") ? score + 0.5 : score + 1;
    }

    /**
     * 下载指定语言字幕原始 JSON（SubtitleParser 原生支持 {body:[{from,to,content}]} 格式）。
     * 找不到对应轨道返回 null。
     */
    public Path downloadSubtitle(String url, Path outDir, String lang, String cookie) {
        BiliMeta m = meta(url, cookie);
        for (SubtitleTrack s : listSubtitles(m, cookie)) {
            if (!s.lan().equals(lang)) {
                continue;
            }
            String raw = rawGet(s.url(), cookie);
            Path out = outDir.resolve("sub.json");
            try {
                Files.writeString(out, raw);
            } catch (IOException e) {
                return null;
            }
            return out;
        }
        return null;
    }

    private List<SubtitleTrack> listSubtitles(BiliMeta m, String cookie) {
        JsonNode data = apiGet(PLAYER_V2_URL
                + (m.aid() > 0 ? "aid=" + m.aid() : "bvid=" + m.bvid()) + "&cid=" + m.cid(), cookie, "字幕信息");
        List<SubtitleTrack> out = new ArrayList<>();
        for (JsonNode s : data.path("subtitle").path("subtitles")) {
            String u = s.path("subtitle_url").asText("");
            if (u.isBlank()) {
                continue;
            }
            if (u.startsWith("//")) {
                u = "https:" + u;
            }
            out.add(new SubtitleTrack(s.path("lan").asText(""), u));
        }
        return out;
    }

    // ================= 接口调用 =================

    /** playurl（DASH）：游客带 try_look=1，配了用户 Cookie 则透传。风控质询（只有 v_voucher）抛异常走回退 */
    private JsonNode playInfo(String url, String cookie) {
        BiliMeta m = meta(url, cookie);
        StringBuilder q = new StringBuilder(m.bvid() != null && !m.bvid().isEmpty()
                ? "bvid=" + m.bvid() : "aid=" + m.aid());
        q.append("&cid=").append(m.cid()).append("&fnval=16");
        boolean guest = cookie == null || cookie.isBlank();
        if (guest) {
            q.append("&try_look=1");
        }
        JsonNode data = apiGet(PLAY_URL + q, cookie, "视频流信息");
        JsonNode dash = data.path("dash");
        boolean hasDash = dash.isObject()
                && (dash.path("video").isArray() && dash.path("video").size() > 0
                || dash.path("audio").isArray() && dash.path("audio").size() > 0);
        boolean hasDurl = data.path("durl").isArray() && data.path("durl").size() > 0;
        if (!hasDash && !hasDurl) {
            log.warn("B 站 playurl 未返回流（风控质询）: bvid={}, keys={}", m.bvid(), fieldNames(data));
            throw new BizException("B 站风控拦截（v_voucher），未返回任何流");
        }
        return data;
    }

    private static String fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names.toString();
    }

    /** GET B 站信封 JSON（code/data/message），code!=0 抛业务异常；WAF 412/403 时轮换头部画像重试 */
    JsonNode apiGet(String url, String cookie, String what) {
        BizException waf = null;
        for (int i = 0; i < HEADER_PROFILES.length; i++) {
            JsonNode root;
            try {
                root = jsonGet(url, cookie, i);
            } catch (BizException e) {
                if (!"HTTP 412".equals(e.getMessage()) && !"HTTP 403".equals(e.getMessage())) {
                    throw e;
                }
                waf = e;
                continue;
            }
            int code = root.path("code").asInt(-1);
            if (code != 0) {
                throw new BizException(what + "失败：B 站接口返回 " + code + " " + root.path("message").asText(""));
            }
            return root.path("data");
        }
        throw waf != null ? waf : new BizException(what + "失败");
    }

    private JsonNode jsonGet(String url, String cookie, int profile) {
        try {
            HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
            conn.setRequestProperty("User-Agent", HEADER_PROFILES[profile][0]);
            if (HEADER_PROFILES[profile][1] != null) {
                conn.setRequestProperty("Referer", HEADER_PROFILES[profile][1]);
            }
            conn.setRequestProperty("Accept", ACCEPT);
            if (cookie != null && !cookie.isBlank()) {
                conn.setRequestProperty("Cookie", cookie);
            }
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(15_000);
            int code = conn.getResponseCode();
            if (code != 200) {
                conn.disconnect();
                throw new BizException("HTTP " + code);
            }
            byte[] body = conn.getInputStream().readAllBytes();
            conn.disconnect();
            return om.readTree(new String(body, StandardCharsets.UTF_8));
        } catch (BizException e) {
            throw e;
        } catch (IOException e) {
            throw new BizException("B 站接口网络异常：" + e.getMessage());
        } catch (Exception e) {
            throw new BizException("B 站接口响应异常");
        }
    }

    /** 直链 GET 原始响应文本（B 站字幕 JSON 无信封，{"body":[…]} 直接返回） */
    private String rawGet(String url, String cookie) {
        try {
            HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Referer", REFERER);
            conn.setRequestProperty("Accept", ACCEPT);
            if (cookie != null && !cookie.isBlank()) {
                conn.setRequestProperty("Cookie", cookie);
            }
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(15_000);
            int code = conn.getResponseCode();
            if (code != 200) {
                conn.disconnect();
                throw new BizException("HTTP " + code);
            }
            byte[] body = conn.getInputStream().readAllBytes();
            conn.disconnect();
            return new String(body, StandardCharsets.UTF_8);
        } catch (BizException e) {
            throw e;
        } catch (IOException e) {
            throw new BizException("B 站接口网络异常：" + e.getMessage());
        }
    }
}
