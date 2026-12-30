package com.vid2note.llm;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.user.ProviderService;
import com.vid2note.user.UserProvider;
import com.vid2note.user.UserProviderMapper;
import com.vid2note.user.UserProviderModel;
import com.vid2note.user.UserProviderModelMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * LLM Token 用量记录器（2026-12-18）：每次成功调用大模型记一行，供 设置→供应商「Token 用量」板块统计。
 * 记录失败只打 warn，绝不影响正常 LLM 调用；服务商未返回 usage 时记 reported=0（未上报次数）。
 */
@Service
public class LlmUsageRecorder {

    private static final Logger log = LoggerFactory.getLogger(LlmUsageRecorder.class);

    private final LlmUsageMapper usageMapper;
    private final UserProviderMapper providerMapper;
    private final UserProviderModelMapper modelMapper;
    private volatile List<ProviderModelRef> providerCache = List.of();
    private volatile long providerCacheAt = 0L;

    public LlmUsageRecorder(LlmUsageMapper usageMapper, UserProviderMapper providerMapper,
                            UserProviderModelMapper modelMapper) {
        this.usageMapper = usageMapper;
        this.providerMapper = providerMapper;
        this.modelMapper = modelMapper;
    }

    /** 服务商返回的 usage（OpenAI 兼容字段；cacheHit 兼容 DeepSeek/OpenAI 两种写法） */
    public record TokenUsage(long promptTokens, long completionTokens, long cacheHitTokens, long totalTokens) {
    }

    private record ProviderModelRef(long providerId, String providerName, String baseUrl, String model) {
    }

    public void record(String baseUrl, String model, TokenUsage usage) {
        try {
            ProviderModelRef p = resolveProvider(baseUrl, model);
            LlmUsage u = new LlmUsage();
            if (p != null) {
                u.setProviderId(p.providerId());
                u.setProviderName(p.providerName());
            } else {
                u.setProviderName(guessProviderName(baseUrl));
            }
            u.setBaseUrl(baseUrl == null ? null : clamp(baseUrl, 512));
            u.setModel(model == null ? null : clamp(model, 128));
            if (usage != null) {
                long prompt = Math.max(0, usage.promptTokens());
                long completion = Math.max(0, usage.completionTokens());
                long total = usage.totalTokens() > 0 ? usage.totalTokens() : prompt + completion;
                u.setPromptTokens(prompt);
                u.setCompletionTokens(completion);
                u.setCacheHitTokens(Math.max(0, usage.cacheHitTokens()));
                u.setTotalTokens(total);
                u.setReported(1);
            } else {
                u.setPromptTokens(0L);
                u.setCompletionTokens(0L);
                u.setCacheHitTokens(0L);
                u.setTotalTokens(0L);
                u.setReported(0);
            }
            u.setCreatedAt(LocalDateTime.now());
            usageMapper.insert(u);
        } catch (Exception e) {
            log.warn("记录 LLM Token 用量失败（不影响调用）: {}", e.getMessage());
        }
    }

    /** 按 baseUrl（+ model 优先）匹配用户配置的供应商+模型，取名称/ID 用于分组统计 */
    private ProviderModelRef resolveProvider(String baseUrl, String model) {
        if (baseUrl == null || baseUrl.isBlank()) return null;
        List<ProviderModelRef> list = providerCache;
        long now = System.currentTimeMillis();
        if (now - providerCacheAt > 30_000L || list.isEmpty()) {
            try {
                List<UserProvider> providers = providerMapper.selectList(new LambdaQueryWrapper<UserProvider>());
                List<UserProviderModel> models = modelMapper.selectList(new LambdaQueryWrapper<UserProviderModel>()
                        .eq(UserProviderModel::getKind, "llm"));
                List<ProviderModelRef> refs = new ArrayList<>();
                for (UserProvider p : providers) {
                    if (p == null) continue;
                    for (UserProviderModel m : models) {
                        if (m != null && p.getId() != null && p.getId().equals(m.getProviderId())) {
                            // 2026-12-21：大模型调用 baseUrl 会经 llmBaseUrl 补 /compatible-mode/v1，这里同口径归一后才能匹配上供应商
                            refs.add(new ProviderModelRef(p.getId(), p.getName(),
                                    ProviderService.llmBaseUrl(p.getBaseUrl(), p.getPreset()), m.getModel()));
                        }
                    }
                }
                list = refs;
                providerCache = refs;
                providerCacheAt = now;
            } catch (Exception e) {
                return null;
            }
        }
        String nb = normUrl(baseUrl);
        ProviderModelRef byUrlOnly = null;
        for (ProviderModelRef p : list) {
            if (p == null || p.baseUrl() == null) continue;
            if (!normUrl(p.baseUrl()).equals(nb)) continue;
            if (model != null && model.equalsIgnoreCase(p.model())) return p;
            if (byUrlOnly == null) byUrlOnly = p;
        }
        return byUrlOnly;
    }

    private static String normUrl(String s) {
        String v = s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    private static String guessProviderName(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) return "未知服务商";
        try {
            String host = URI.create(baseUrl.trim()).getHost();
            if (host != null && !host.isBlank()) {
                return host.startsWith("www.") ? host.substring(4) : host;
            }
        } catch (Exception ignored) {
        }
        return "未知服务商";
    }

    private static String clamp(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
