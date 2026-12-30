package com.vid2note.follow;

import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.pipeline.BilibiliCollectionClient;
import com.vid2note.pipeline.BilibiliCollectionClient.CollectionArchive;
import com.vid2note.pipeline.BilibiliClient;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 合集/播放列表探测（2026-12-26）：
 * - B站：走原生合集/视频列表接口（免 Cookie 可用，带 Cookie 更好）；
 * - YouTube：走 yt-dlp flat 播放列表（有代理配置时走代理）。
 * 数据口径：entries 始终按合集/列表自然顺序（entryIndex 升序，新条目在尾部追加）；
 * 最多取 MAX_ENTRIES 条：超过时取列表尾部最近 MAX_ENTRIES 条（B站分页从尾部页取）。
 */
@Service
public class CollectionListProbe {

    public static final int MAX_ENTRIES = 500;
    private static final int BILI_PAGE_SIZE = 100;

    private final BilibiliCollectionClient biliCollections;
    private final CreatorListProbe listProbe;
    private final FollowPlatformSupport platformSupport;
    private final BilibiliClient bilibiliClient;

    public CollectionListProbe(BilibiliCollectionClient biliCollections, CreatorListProbe listProbe,
                               FollowPlatformSupport platformSupport, BilibiliClient bilibiliClient) {
        this.biliCollections = biliCollections;
        this.listProbe = listProbe;
        this.platformSupport = platformSupport;
        this.bilibiliClient = bilibiliClient;
    }

    public record Entry(String videoId, String title, Double duration, String cover,
                        Long publishEpoch, Integer entryIndex) {
    }

    public record Meta(String name, String ownerUid, String ownerName, String cover, Integer total) {
    }

    public record Snapshot(Meta meta, List<Entry> entries) {
    }

    @FunctionalInterface
    private interface PageLoader {
        List<CollectionArchive> load(int pageNum, int pageSize);
    }

    /** 解析合集/播放列表元信息（会实际访问平台校验可访问性，不写库）。 */
    public Meta resolve(String platform, String collectionType, String collectionId, String ownerUid, long userId) {
        if (Platforms.BILIBILI.equals(platform)) {
            return resolveBilibili(collectionType, collectionId, ownerUid, userId);
        }
        if (Platforms.YOUTUBE.equals(platform)) {
            var page = listProbe.probePlaylist(youtubeUrl(collectionId), 1,
                    platformSupport.cookieSpec(userId, Platforms.YOUTUBE), platformSupport.proxyFor(Platforms.YOUTUBE));
            var info = page.info();
            String name = info.title() == null || info.title().isBlank() ? "播放列表 " + collectionId : info.title();
            return new Meta(name, info.ownerUid(), info.ownerName(), info.cover(),
                    info.total() == null ? 0 : info.total());
        }
        throw new BizException("暂不支持该平台的合集订阅");
    }

    private Meta resolveBilibili(String type, String id, String mid, long userId) {
        String cookie = platformSupport.rawCookie(userId, Platforms.BILIBILI);
        if ("series".equals(type)) {
            var meta = biliCollections.findSeriesMeta(mid, id, cookie);
            var page = biliCollections.seriesArchives(mid, id, 1, 1, cookie);
            String cover = meta != null && meta.cover() != null ? meta.cover()
                    : (page.archives().isEmpty() ? null : page.archives().get(0).cover());
            String name = meta != null && meta.name() != null ? meta.name() : "视频列表 " + id;
            return new Meta(name, mid, ownerName(mid, cookie), cover, page.total());
        }
        var page = biliCollections.seasonArchives(mid, id, 1, 1, cookie);
        return new Meta(page.name(), mid, ownerName(mid, cookie), page.cover(), page.total());
    }

    private String ownerName(String mid, String cookie) {
        BilibiliClient.SpaceInfo info = bilibiliClient.spaceInfo(mid, cookie);
        return info == null ? null : info.name();
    }

    /** 拉取合集/播放列表条目（按自然顺序，最多 limit 且不超过 MAX_ENTRIES）。 */
    public Snapshot fetch(String platform, String collectionType, String collectionId, String ownerUid,
                          long userId, int limit) {
        int cap = Math.min(Math.max(limit, 1), MAX_ENTRIES);
        if (Platforms.BILIBILI.equals(platform)) {
            String cookie = platformSupport.rawCookie(userId, Platforms.BILIBILI);
            if ("series".equals(collectionType)) {
                return fetchBilibiliSeries(midOr(ownerUid), collectionId, cookie, cap);
            }
            return fetchBilibiliSeason(midOr(ownerUid), collectionId, cookie, cap);
        }
        if (Platforms.YOUTUBE.equals(platform)) {
            var page = listProbe.probePlaylist(youtubeUrl(collectionId), cap,
                    platformSupport.cookieSpec(userId, Platforms.YOUTUBE), platformSupport.proxyFor(Platforms.YOUTUBE));
            List<Entry> entries = new ArrayList<>();
            for (int i = 0; i < page.entries().size(); i++) {
                var e = page.entries().get(i);
                entries.add(new Entry(e.videoId(), e.title(),
                        e.duration() == null ? null : e.duration().doubleValue(),
                        e.cover(), e.publishEpoch(), i));
            }
            var info = page.info();
            String name = info.title() == null || info.title().isBlank() ? "播放列表 " + collectionId : info.title();
            Meta meta = new Meta(name, info.ownerUid(), info.ownerName(), info.cover(),
                    info.total() == null ? entries.size() : info.total());
            return new Snapshot(meta, entries);
        }
        throw new BizException("暂不支持该平台的合集订阅");
    }

    private Snapshot fetchBilibiliSeason(String mid, String id, String cookie, int cap) {
        var first = biliCollections.seasonArchives(mid, id, 1, BILI_PAGE_SIZE, cookie);
        List<Entry> entries = pagedEntries(first.total(), first.archives(), cap,
                (pn, ps) -> biliCollections.seasonArchives(mid, id, pn, ps, cookie).archives());
        return new Snapshot(new Meta(first.name(), mid, null, first.cover(), first.total()), entries);
    }

    private Snapshot fetchBilibiliSeries(String mid, String id, String cookie, int cap) {
        var first = biliCollections.seriesArchives(mid, id, 1, BILI_PAGE_SIZE, cookie);
        List<Entry> entries = pagedEntries(first.total(), first.archives(), cap,
                (pn, ps) -> biliCollections.seriesArchives(mid, id, pn, ps, cookie).archives());
        String cover = first.archives().isEmpty() ? null : first.archives().get(0).cover();
        return new Snapshot(new Meta(null, mid, null, cover, first.total()), entries);
    }

    private List<Entry> pagedEntries(int total, List<CollectionArchive> firstPage, int cap, PageLoader loader) {
        int totalCount = total > 0 ? total : firstPage.size();
        int lastPage = Math.max(1, (totalCount + BILI_PAGE_SIZE - 1) / BILI_PAGE_SIZE);
        int pagesWanted = Math.max(1, (cap + BILI_PAGE_SIZE - 1) / BILI_PAGE_SIZE);
        int startPage = Math.max(1, lastPage - pagesWanted + 1);
        List<Entry> out = new ArrayList<>();
        for (int pn = startPage; pn <= lastPage; pn++) {
            List<CollectionArchive> archives = pn == 1 ? firstPage : loader.load(pn, BILI_PAGE_SIZE);
            appendArchiveEntries(out, archives, pn, totalCount);
        }
        if (out.size() > cap) {
            return new ArrayList<>(out.subList(out.size() - cap, out.size()));
        }
        return out;
    }

    private static void appendArchiveEntries(List<Entry> out, List<CollectionArchive> archives, int pageNum, int total) {
        for (int i = 0; i < archives.size(); i++) {
            int idx = (pageNum - 1) * BILI_PAGE_SIZE + i;
            if (idx >= total) break;
            CollectionArchive a = archives.get(i);
            out.add(new Entry(a.videoId(), a.title(), a.duration(), a.cover(), a.publishEpoch(), idx));
        }
    }

    private static String youtubeUrl(String listId) {
        return "https://www.youtube.com/playlist?list=" + listId;
    }

    private static String midOr(String ownerUid) {
        if (ownerUid == null || ownerUid.isBlank()) {
            throw new BizException("B站合集缺少 UP 主 UID，请重新粘贴合集链接");
        }
        return ownerUid;
    }
}
