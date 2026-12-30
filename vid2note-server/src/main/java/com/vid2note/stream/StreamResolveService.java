package com.vid2note.stream;

import com.vid2note.common.util.CacheGuard;
import com.vid2note.common.util.Platforms;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.DouyinClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.VideoTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 在线播放流地址解析与缓存（B 站等 DASH 平台的 CDN 直链有时效，约 1 小时）。
 * 缓存 30 分钟；代理遇到 403 时 invalidate 强制重解析。
 * 清晰度按档位分别解析缓存（yt-dlp 解析一次需数秒）；invalidate 清整个任务。
 * 抖音：Argus 风控下 yt-dlp 不可用，走移动端接口取各档位 CDN 直链（整档位列表一次缓存，直链含音轨）。
 */
@Service
public class StreamResolveService {

    private static final Logger log = LoggerFactory.getLogger(StreamResolveService.class);

    private static final long CACHE_TTL_MS = 30 * 60 * 1000L;

    private final YtDlpClient ytDlp;
    private final DouyinClient douyinClient;
    private final BilibiliClient bilibiliClient;
    private final com.vid2note.config.AppProperties props;
    /** 非抖音平台：taskId → (清晰度上限 → 直链) */
    private final Map<Long, Map<Integer, CacheEntry>> cache = new ConcurrentHashMap<>();
    /** 抖音：taskId → 档位列表（一次接口调用带回全部档位，无需按清晰度重复请求） */
    private final Map<Long, DouyinEntry> douyinCache = new ConcurrentHashMap<>();

    private record CacheEntry(String videoUrl, long expireAt) {
    }

    private record DouyinEntry(DouyinClient.DouyinInfo info, long expireAt) {
    }

    public StreamResolveService(YtDlpClient ytDlp, DouyinClient douyinClient, BilibiliClient bilibiliClient,
                                com.vid2note.config.AppProperties props) {
        this.ytDlp = ytDlp;
        this.douyinClient = douyinClient;
        this.bilibiliClient = bilibiliClient;
        this.props = props;
    }

    /** 取视频流直链（无声 DASH 视频轨或合成流），q 为清晰度上限（360/480/720/1080），失败抛业务异常 */
    public String videoUrlFor(VideoTask task, YtDlpClient.CookieSpec cookie, int q) {
        return videoUrlFor(task, cookie, null, q);
    }

    /** rawCookie：B 站原生接口透传的用户 Cookie（其余平台不用） */
    public String videoUrlFor(VideoTask task, YtDlpClient.CookieSpec cookie, String rawCookie, int q) {
        if (Platforms.DOUYIN.equals(task.getPlatform())) {
            return douyinInfoFor(task).urlForHeight(q);
        }
        if (Platforms.BILIBILI.equals(task.getPlatform())) {
            return biliUrlFor(task, cookie, rawCookie, q);
        }
        if (cache.size() > 2000) {
            cache.clear(); // 按任务无逐出的缓存护栏（条目自带过期语义，清空安全）
        }
        Map<Integer, CacheEntry> perQuality = cache.computeIfAbsent(task.getId(), k -> new ConcurrentHashMap<>());
        CacheEntry entry = perQuality.get(q);
        if (entry != null && entry.expireAt() > System.currentTimeMillis()) {
            return entry.videoUrl();
        }
        String proxy = Platforms.needsProxy(task.getPlatform()) ? props.getYtdlpProxy() : null;
        YtDlpClient.StreamCandidates candidates = ytDlp.resolveStream(task.getSourceUrl(), cookie, null, proxy, q);
        String cdnUrl = candidates.videoUrl();
        perQuality.put(q, new CacheEntry(cdnUrl, System.currentTimeMillis() + CACHE_TTL_MS));
        log.info("已解析在线播放流: taskId={}, 清晰度<={}p", task.getId(), q);
        return cdnUrl;
    }

    /**
     * B 站原生解析（风控下 yt-dlp 必被 v_voucher 拦）：playurl 游客 try_look 即可取流。
     * 失败回退 yt-dlp（配了真实用户 Cookie 的场景兜底）。
     */
    private String biliUrlFor(VideoTask task, YtDlpClient.CookieSpec cookie, String rawCookie, int q) {
        if (cache.size() > 2000) {
            cache.clear(); // 按任务无逐出的缓存护栏（条目自带过期语义，清空安全）
        }
        Map<Integer, CacheEntry> perQuality = cache.computeIfAbsent(task.getId(), k -> new ConcurrentHashMap<>());
        CacheEntry entry = perQuality.get(q);
        if (entry != null && entry.expireAt() > System.currentTimeMillis()) {
            return entry.videoUrl();
        }
        String cdnUrl;
        try {
            cdnUrl = bilibiliClient.resolveStream(task.getSourceUrl(), rawCookie, q).videoUrl();
        } catch (com.vid2note.common.exception.BizException e) {
            if (com.vid2note.pipeline.BilibiliClient.isCheeseSeason(task.getSourceUrl())) {
                // 课程季节链接：回退 yt-dlp 只会拿到播放列表 JSON（解析不出单集流），直接给引导文案
                throw new com.vid2note.common.exception.BizException(
                        com.vid2note.pipeline.BilibiliClient.CHEESE_SEASON_MSG);
            }
            log.info("B 站原生解析失败，回退 yt-dlp: taskId={}, reason={}", task.getId(), e.getMessage());
            cdnUrl = ytDlp.resolveStream(task.getSourceUrl(), cookie, null, null, q).videoUrl();
        }
        perQuality.put(q, new CacheEntry(cdnUrl, System.currentTimeMillis() + CACHE_TTL_MS));
        log.info("已解析 B 站播放流: taskId={}, 清晰度<={}p", task.getId(), q);
        return cdnUrl;
    }

    private DouyinClient.DouyinInfo douyinInfoFor(VideoTask task) {
        DouyinEntry entry = douyinCache.get(task.getId());
        if (entry != null && entry.expireAt() > System.currentTimeMillis()) {
            return entry.info();
        }
        DouyinClient.DouyinInfo info = douyinClient.resolve(task.getSourceUrl());
        CacheGuard.clearIfOver(douyinCache, 2000);
        douyinCache.put(task.getId(), new DouyinEntry(info, System.currentTimeMillis() + CACHE_TTL_MS));
        log.info("已解析抖音播放流: taskId={}, 档位数={}", task.getId(), info.variants().size());
        return info;
    }

    public void invalidate(long taskId) {
        cache.remove(taskId);
        douyinCache.remove(taskId);
    }
}
