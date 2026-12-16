package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 微信视频号元数据解析（2026-10）：
 * sph 分享短链 301 到 channels.weixin.qq.com/finder-preview 页，其数据接口
 * POST /finder-preview/api/feed/get_feed_info 免登录可取标题/作者/封面/统计。
 * 但视频流（h264/h265VideoInfo）仅在有微信客户端签发 generalToken 时下发——
 * 纯链接解析无法取流，各家下载工具（res-downloader 等）均靠本地代理抓微信客户端流量，
 * 故本客户端只做元数据识别，用于创建任务时给出精准引导。
 *
 * 请求通道（关键）：必须经 curl 子进程发起——腾讯 EdgeOne WAF 按 TLS 指纹拦截，
 * JVM JSSE 握手直接 401 permission verification failed（宿主机/容器内均复现），
 * curl/python 等 OpenSSL 系客户端正常（同机同参对照实测）。
 */
@Service
public class WechatFinderClient {

    private static final Logger log = LoggerFactory.getLogger(WechatFinderClient.class);

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final String PAGE_BASE = "https://channels.weixin.qq.com/finder-preview/pages/sph?id=";
    private static final String API_URL =
            "https://channels.weixin.qq.com/finder-preview/api/feed/get_feed_info";
    private static final String API_ORIGIN = "https://channels.weixin.qq.com";
    /** sph 短链（weixin.qq.com/sph/xxx）与已展开页（…pages/sph?id=xxx）两种形态 */
    private static final Pattern SPH_ID = Pattern.compile("(?:sph/|[?&]id=)([A-Za-z0-9]+)");

    private final YtDlpClient ytDlp;
    private final ObjectMapper om;

    public WechatFinderClient(YtDlpClient ytDlp, ObjectMapper om) {
        this.ytDlp = ytDlp;
        this.om = om;
    }

    /** 解析结果：标题 / 作者 / 封面 / 发布时间（epoch 秒，可空） */
    public record FinderInfo(String title, String author, String cover, Long publishEpoch) {
    }

    public String extractId(String url) {
        Matcher m = SPH_ID.matcher(url == null ? "" : url);
        return m.find() ? m.group(1) : null;
    }

    /** 短链展开 → 提取 sph id → 调 finder-preview 接口 → 取元数据 */
    public FinderInfo resolve(String url) {
        String id = extractId(url);
        if (id == null) {
            id = extractId(ytDlp.resolveUrl(url));
        }
        if (id == null) {
            throw new BizException("无法从链接中识别视频号内容 ID");
        }

        String pageUrl = PAGE_BASE + id;
        String body = "{\"baseReq\":{\"generalToken\":\"\"},\"shortUri\":\"" + id + "\"}";
        String apiWithParams = API_URL + "?_rid=" + UUID.randomUUID().toString().replace("-", "")
                + "&_pageUrl=" + URLEncoder.encode(pageUrl, StandardCharsets.UTF_8);
        JsonNode root;
        try {
            // TLS 指纹被 WAF 拦 JVM，必须走 curl 子进程（容器内自带；参数数组直传无 shell 注入面）
            Process p = new ProcessBuilder(
                    "curl", "-s", "--max-time", "20", "-X", "POST", apiWithParams,
                    "-H", "Content-Type: application/json",
                    "-H", "User-Agent: " + UA,
                    "-H", "Referer: " + pageUrl,
                    "-H", "Origin: " + API_ORIGIN,
                    "--data", body)
                    .start();
            byte[] out;
            try (InputStream in = p.getInputStream()) {
                out = in.readAllBytes();
            }
            if (!p.waitFor(25, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new BizException("视频号接口请求超时");
            }
            if (p.exitValue() != 0) {
                throw new BizException("视频号接口请求失败（curl 退出码 " + p.exitValue() + "）");
            }
            root = om.readTree(new String(out, StandardCharsets.UTF_8));
        } catch (BizException e) {
            throw e;
        } catch (IOException e) {
            throw new BizException("视频号接口网络异常：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("视频号解析被中断");
        } catch (Exception e) {
            log.warn("视频号解析异常: {}", e.getMessage());
            throw new BizException("视频号接口响应异常");
        }

        if (root.path("errCode").asInt(-1) != 0) {
            throw new BizException("视频号接口校验失败（" + root.path("errMsg").asText("未知") + "）");
        }
        JsonNode data = root.path("data");
        JsonNode feed = data.path("feedInfo");
        if (!feed.isObject() || feed.path("description").asText("").isEmpty() && feed.path("coverUrl").asText("").isEmpty()) {
            throw new BizException("接口未返回内容详情（可能已删除或仅微信内可见）");
        }
        long epoch = feed.path("createtime").asLong(0);
        return new FinderInfo(
                feed.path("description").asText(null),
                data.path("authorInfo").path("nickname").asText(null),
                feed.path("coverUrl").asText(null),
                epoch > 0 ? epoch : null);
    }

    /** 供日志/引导文案使用的简短标识「《标题》（作者）」，解析失败返回空串 */
    public String describe(String url) {
        try {
            FinderInfo info = resolve(url);
            StringBuilder sb = new StringBuilder();
            if (info.title() != null && !info.title().isBlank()) {
                String t = info.title();
                sb.append("已识别视频号内容《").append(t.length() > 40 ? t.substring(0, 40) + "…" : t).append("》");
                if (info.author() != null && !info.author().isBlank()) {
                    sb.append("（作者：").append(info.author()).append("）");
                }
                sb.append("。");
            }
            return sb.toString();
        } catch (Exception e) {
            log.info("视频号元数据识别未成功: {}", e.getMessage());
            return "";
        }
    }
}
