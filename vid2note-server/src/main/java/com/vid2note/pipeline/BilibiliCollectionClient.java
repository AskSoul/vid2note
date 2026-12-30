package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * B站合集（season）/ 视频列表（series）原生接口客户端（2026-12-26 合集订阅）。
 * 独立于 BilibiliClient（后者已接近 800 行门禁线），复用其包内 apiGet 信封解析与头部画像轮换。
 * 实测（免 Cookie 亦可访问）：
 *  - 合集元信息/条目：x/polymer/web-space/seasons_archives_list
 *  - 视频列表元信息：x/polymer/web-space/seasons_series_list 的 series_list[].meta
 *  - 视频列表条目：x/series/archives（ps=100 可用；sort=asc 按发布顺序，新视频追加在尾部）
 */
@Service
public class BilibiliCollectionClient {

    private final BilibiliClient bilibiliClient;

    public BilibiliCollectionClient(BilibiliClient bilibiliClient) {
        this.bilibiliClient = bilibiliClient;
    }

    public record CollectionArchive(String videoId, String url, String title, Double duration,
                                    String cover, Long publishEpoch) {
    }

    public record SeasonPage(String name, String cover, String ownerUid, int total,
                             List<CollectionArchive> archives) {
    }

    public record SeriesPage(int total, List<CollectionArchive> archives) {
    }

    public record SeriesMeta(String name, String cover, String ownerUid, int total) {
    }

    public SeasonPage seasonArchives(String mid, String seasonId, int pageNum, int pageSize, String cookie) {
        String url = "https://api.bilibili.com/x/polymer/web-space/seasons_archives_list?mid="
                + mid + "&season_id=" + seasonId + "&page_num=" + pageNum + "&page_size=" + pageSize;
        JsonNode data = bilibiliClient.apiGet(url, cookie, "B站合集");
        return parseSeasonPage(data);
    }

    public SeriesPage seriesArchives(String mid, String seriesId, int pageNum, int pageSize, String cookie) {
        String url = "https://api.bilibili.com/x/series/archives?mid=" + mid
                + "&series_id=" + seriesId + "&only_normal=true&sort=asc&pn=" + pageNum + "&ps=" + pageSize;
        JsonNode data = bilibiliClient.apiGet(url, cookie, "B站视频列表");
        return parseSeriesPage(data);
    }

    /** 分页查 seasons_series_list 找 series 元信息（列表接口每页 20 个，最多翻 10 页）。 */
    public SeriesMeta findSeriesMeta(String mid, String seriesId, String cookie) {
        for (int page = 1; page <= 10; page++) {
            JsonNode data = bilibiliClient.apiGet(
                    "https://api.bilibili.com/x/polymer/web-space/seasons_series_list?mid=" + mid
                            + "&page_num=" + page + "&page_size=20", cookie, "B站视频列表元信息");
            SeriesMeta meta = parseSeriesMeta(data, seriesId);
            if (meta != null) return meta;
            JsonNode pageInfo = data.path("items_lists").path("page");
            int total = pageInfo.path("total").asInt(0);
            if (total <= page * 20) break;
        }
        return null;
    }

    static SeasonPage parseSeasonPage(JsonNode data) {
        JsonNode meta = data.path("meta");
        int total = firstPositive(data.path("page").path("total").asInt(0),
                data.path("page").path("size").asInt(0), meta.path("total").asInt(0),
                data.path("archives").size());
        String name = firstText(meta.path("name").asText(null), meta.path("title").asText(null));
        String cover = normalizeCover(meta.path("cover").asText(null));
        String ownerUid = meta.hasNonNull("mid") ? meta.path("mid").asText() : null;
        return new SeasonPage(name, cover, ownerUid, total, parseArchives(data.path("archives")));
    }

    static SeriesPage parseSeriesPage(JsonNode data) {
        List<CollectionArchive> archives = parseArchives(data.path("archives"));
        int total = data.path("page").path("total").asInt(0);
        if (total <= 0) total = archives.size();
        return new SeriesPage(total, archives);
    }

    static SeriesMeta parseSeriesMeta(JsonNode data, String seriesId) {
        JsonNode list = data.path("items_lists").path("series_list");
        if (!list.isArray()) return null;
        for (JsonNode item : list) {
            JsonNode meta = item.path("meta");
            String id = meta.hasNonNull("series_id") ? meta.path("series_id").asText()
                    : firstText(meta.path("id").asText(null), item.path("series_id").asText(null));
            if (!seriesId.equals(id)) continue;
            int total = meta.path("total").asInt(0);
            return new SeriesMeta(firstText(meta.path("name").asText(null), meta.path("title").asText(null)),
                    normalizeCover(meta.path("cover").asText(null)),
                    meta.hasNonNull("mid") ? meta.path("mid").asText() : null, total);
        }
        return null;
    }

    private static List<CollectionArchive> parseArchives(JsonNode arr) {
        List<CollectionArchive> out = new ArrayList<>();
        if (arr == null || !arr.isArray()) return out;
        for (JsonNode a : arr) {
            String bvid = a.path("bvid").asText(null);
            if (bvid == null || bvid.isBlank()) continue;
            Double duration = a.path("duration").asDouble(0) > 0 ? a.path("duration").asDouble() : null;
            Long pub = null;
            if (a.path("pubdate").asLong(0) > 0) pub = a.path("pubdate").asLong();
            else if (a.path("ctime").asLong(0) > 0) pub = a.path("ctime").asLong();
            out.add(new CollectionArchive(bvid, "https://www.bilibili.com/video/" + bvid,
                    a.path("title").asText(null), duration, normalizeCover(a.path("pic").asText(null)), pub));
        }
        return out;
    }

    private static int firstPositive(int... vals) {
        for (int v : vals) {
            if (v > 0) return v;
        }
        return 0;
    }

    private static String firstText(String... vals) {
        for (String v : vals) {
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }

    static String normalizeCover(String url) {
        if (url == null || url.isBlank()) return null;
        String u = url.trim();
        if (u.startsWith("//")) return "https:" + u;
        if (u.startsWith("http://")) return "https://" + u.substring(7);
        return u;
    }
}
