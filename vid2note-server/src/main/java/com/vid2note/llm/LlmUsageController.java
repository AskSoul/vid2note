package com.vid2note.llm;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.common.api.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LLM Token 用量统计（2026-12-18）：供 设置→供应商「Token 用量」板块展示。
 * 数据源 = llm_usage 表（LlmClient 每次成功调用记一行；服务商未报 usage 的记 reported=0，不计入 Token 总量）。
 * 单用户本地库，直接全量聚合（区间内行数规模很小）；按小时（≤26h）/按天分桶。
 */
@RestController
@RequestMapping("/api/llm-usage")
public class LlmUsageController {

    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final LlmUsageMapper usageMapper;

    public LlmUsageController(LlmUsageMapper usageMapper) {
        this.usageMapper = usageMapper;
    }

    public record Summary(long totalTokens, long promptTokens, long completionTokens, long cacheHitTokens,
                          long calls, long unreportedCalls) {
    }

    public record Bucket(String key, String label, long totalTokens, long promptTokens, long completionTokens,
                         long calls) {
    }

    public record Group(String provider, String model, long totalTokens, long promptTokens, long completionTokens,
                        long cacheHitTokens, long calls) {
    }

    public record UsageVO(Summary summary, List<Bucket> buckets, List<Group> providers, List<Group> models,
                          String from, String to, String granularity) {
    }

    @GetMapping
    public Result<UsageVO> usage(@RequestParam(required = false) String range,
                                 @RequestParam(required = false) String from,
                                 @RequestParam(required = false) String to) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime fromDt;
        LocalDateTime toDt;
        if (from != null && !from.isBlank() && to != null && !to.isBlank()) {
            fromDt = parseTime(from.trim(), false);
            toDt = parseTime(to.trim(), true);
        } else {
            String r = range == null || range.isBlank() ? "7d" : range.trim();
            switch (r) {
                case "24h" -> fromDt = now.minusHours(24);
                case "30d" -> fromDt = now.toLocalDate().minusDays(29).atStartOfDay();
                case "90d" -> fromDt = now.toLocalDate().minusDays(89).atStartOfDay();
                default -> fromDt = now.toLocalDate().minusDays(6).atStartOfDay();
            }
            toDt = now;
        }
        if (fromDt == null) fromDt = now.minusDays(6);
        if (toDt == null || toDt.isBefore(fromDt)) toDt = now;

        List<LlmUsage> rows = usageMapper.selectList(new LambdaQueryWrapper<LlmUsage>()
                .ge(LlmUsage::getCreatedAt, fromDt)
                .le(LlmUsage::getCreatedAt, toDt)
                .orderByAsc(LlmUsage::getCreatedAt));

        boolean hourly = Duration.between(fromDt, toDt).toHours() <= 26;
        String granularity = hourly ? "hour" : "day";

        // 分桶初始化（覆盖区间内所有时间点，没有调用的补 0）
        Map<String, Bucket> bucketMap = new LinkedHashMap<>();
        if (hourly) {
            LocalDateTime t = fromDt.truncatedTo(ChronoUnit.HOURS);
            LocalDateTime end = toDt.truncatedTo(ChronoUnit.HOURS);
            while (!t.isAfter(end)) {
                String key = t.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:00"));
                String label = t.format(DateTimeFormatter.ofPattern("HH:00"));
                bucketMap.put(key, new Bucket(key, label, 0, 0, 0, 0));
                t = t.plusHours(1);
            }
        } else {
            LocalDate d = fromDt.toLocalDate();
            LocalDate end = toDt.toLocalDate();
            while (!d.isAfter(end)) {
                String key = d.toString();
                String label = d.getMonthValue() + "/" + d.getDayOfMonth();
                bucketMap.put(key, new Bucket(key, label, 0, 0, 0, 0));
                d = d.plusDays(1);
            }
        }

        long total = 0;
        long prompt = 0;
        long completion = 0;
        long cache = 0;
        long unreported = 0;
        Map<String, long[]> byProvider = new LinkedHashMap<>(); // provider -> [total, prompt, completion, cache, calls]
        Map<String, long[]> byModel = new LinkedHashMap<>(); // provider \u0000 model -> [..]
        Map<String, String> modelProvider = new LinkedHashMap<>();
        Map<String, String> modelName = new LinkedHashMap<>();

        for (LlmUsage row : rows) {
            boolean reported = row.getReported() != null && row.getReported() == 1;
            long rt = reported ? nz(row.getTotalTokens()) : 0;
            long rp = reported ? nz(row.getPromptTokens()) : 0;
            long rc = reported ? nz(row.getCompletionTokens()) : 0;
            long rh = reported ? nz(row.getCacheHitTokens()) : 0;
            if (!reported) unreported++;
            total += rt;
            prompt += rp;
            completion += rc;
            cache += rh;

            String prov = row.getProviderName() == null || row.getProviderName().isBlank()
                    ? "未知服务商" : row.getProviderName();
            String mdl = row.getModel() == null || row.getModel().isBlank() ? "未知模型" : row.getModel();

            String bkey = bucketKey(row.getCreatedAt(), hourly, now);
            Bucket b = bucketMap.get(bkey);
            if (b == null) {
                b = new Bucket(bkey, bucketLabel(row.getCreatedAt(), hourly), 0, 0, 0, 0);
                bucketMap.put(bkey, b);
            }
            bucketMap.put(bkey, new Bucket(b.key(), b.label(), b.totalTokens() + rt, b.promptTokens() + rp,
                    b.completionTokens() + rc, b.calls() + 1));

            long[] pa = byProvider.computeIfAbsent(prov, k -> new long[5]);
            pa[0] += rt; pa[1] += rp; pa[2] += rc; pa[3] += rh; pa[4]++;

            String mkey = prov + "\u0000" + mdl;
            long[] ma = byModel.computeIfAbsent(mkey, k -> new long[5]);
            ma[0] += rt; ma[1] += rp; ma[2] += rc; ma[3] += rh; ma[4]++;
            modelProvider.put(mkey, prov);
            modelName.put(mkey, mdl);
        }

        List<Bucket> buckets = new ArrayList<>(bucketMap.values());
        List<Group> providers = new ArrayList<>();
        for (Map.Entry<String, long[]> e : byProvider.entrySet()) {
            long[] v = e.getValue();
            providers.add(new Group(e.getKey(), null, v[0], v[1], v[2], v[3], v[4]));
        }
        providers.sort((a, b) -> a.totalTokens() != b.totalTokens()
                ? Long.compare(b.totalTokens(), a.totalTokens()) : Long.compare(b.calls(), a.calls()));
        List<Group> models = new ArrayList<>();
        for (Map.Entry<String, long[]> e : byModel.entrySet()) {
            long[] v = e.getValue();
            models.add(new Group(modelProvider.get(e.getKey()), modelName.get(e.getKey()), v[0], v[1], v[2], v[3], v[4]));
        }
        models.sort((a, b) -> a.totalTokens() != b.totalTokens()
                ? Long.compare(b.totalTokens(), a.totalTokens()) : Long.compare(b.calls(), a.calls()));

        Summary summary = new Summary(total, prompt, completion, cache, rows.size(), unreported);
        return Result.ok(new UsageVO(summary, buckets, providers, models,
                fromDt.format(DT), toDt.format(DT), granularity));
    }

    private static String bucketKey(LocalDateTime t, boolean hourly, LocalDateTime fallbackNow) {
        LocalDateTime x = t == null ? fallbackNow : t;
        return hourly ? x.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:00")) : x.toLocalDate().toString();
    }

    private static String bucketLabel(LocalDateTime t, boolean hourly) {
        LocalDateTime x = t == null ? LocalDateTime.now() : t;
        return hourly ? x.format(DateTimeFormatter.ofPattern("HH:00"))
                : x.getMonthValue() + "/" + x.getDayOfMonth();
    }

    private static long nz(Long v) {
        return v == null ? 0L : v;
    }

    /** 支持 yyyy-MM-dd（起始=00:00:00 / 结束=23:59:59）与 yyyy-MM-ddTHH:mm:ss / yyyy-MM-dd HH:mm:ss */
    private static LocalDateTime parseTime(String s, boolean endOfDay) {
        try {
            if (s.length() <= 10) {
                LocalDate d = LocalDate.parse(s);
                return endOfDay ? d.atTime(23, 59, 59) : d.atStartOfDay();
            }
            return LocalDateTime.parse(s.replace(' ', 'T'));
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
