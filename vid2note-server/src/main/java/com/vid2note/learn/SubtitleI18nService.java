package com.vid2note.learn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.vid2note.asr.Cue;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.CacheGuard;
import com.vid2note.common.util.RetrySupport;
import com.vid2note.common.util.StripedLocks;
import com.vid2note.llm.LlmClient;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskService;
import com.vid2note.user.ProviderService;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserProvider;
import com.vid2note.user.UserSetting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * 双语字幕译文缓存（cues-i18n.json 产物）：把整表字幕按语言（zh/en）用 LLM 翻译后缓存，
 * 播放器切换字幕语言 / 开启双语时秒级命中。文稿重新生成后缓存随产物一并失效（TaskService.regen）。
 * 异步执行：startTranslate 入池即返回，前端轮询 GET 查看进度与结果。
 */
@Service
public class SubtitleI18nService {

    private static final Logger log = LoggerFactory.getLogger(SubtitleI18nService.class);

    /** 每批送翻句数（一批一次 LLM 调用） */
    private static final int CHUNK_SIZE = 30;
    /** 批间并行度 */
    private static final int PARALLEL = 4;
    /** 语言检测抽样 cue 条数 */
    private static final int DETECT_SAMPLE = 400;

    private static final String SYS_PROMPT = """
            你是专业的视频字幕翻译。把用户给出的编号行逐行翻译成目标语言。每行是一个独立字幕片段（可能不完整），\
            译文必须与行一一对应：不得合并相邻行、不得把一行拆成多行、不得调整行序，语句不完整的片段也按该片段含义单独翻译。\
            语气口语自然、简洁准确、符合字幕风格，专有名词按通行译法。

            输出格式（严格遵守）：每行输出一条「序号|||译文」，序号与输入编号完全一致、顺序不变，例如：
            1|||Hello, today we talk about learning English.
            2|||The first step is to turn off the subtitles.
            除这些编号行外不要输出任何其他内容——不要 JSON、不要解释、不要在译文里再加序号或引号。""";

    /** 状态 VO：videoLang=视频语言（文稿检测），zh/en=译文（null=未翻译），translating*=翻译中，error=最近一次失败原因 */
    public record SubtitleI18nVO(String videoLang, List<Cue> zh, List<Cue> en,
                                 boolean translatingZh, boolean translatingEn, String error) {
    }

    /** 翻译任务：taskId+lang → 请求用户（LLM 配置按用户取） */
    private record Job(long taskId, long userId, String lang) {
    }

    private final TaskService taskService;
    private final ProviderService providerService;
    private final SettingsService settingsService;
    private final LlmClient llmClient;
    private final ObjectMapper om;

    /** 批次执行池（守护线程，随 JVM 退出）：只跑单批 LLM 调用，在途请求全局上限=PARALLEL */
    private final ExecutorService batchPool;
    /** 任务协调池：translateTask 在其中阻塞等待批次完成，必须与批次池分开——
     *  若共用一个池，并发任务数达到池上限时协调线程把线程占满，排队的批次永远得不到线程 → 死锁 */
    private final ExecutorService jobPool;
    /** 进行中的翻译（去重 + 状态展示） */
    private final ConcurrentHashMap<Long, Set<String>> running = new ConcurrentHashMap<>();
    /** 最近一次翻译失败原因（成功后清除） */
    private final ConcurrentHashMap<Long, String> lastError = new ConcurrentHashMap<>();
    /** 每任务写文件锁（按任务 id 条带映射固定锁数组，防同任务双语并发合并写入互踩且不随任务增长） */
    private final StripedLocks fileLocks = new StripedLocks(64);
    /** cues.json 语言检测缓存（mtime 失效，与 VocabService 同策略） */
    private final ConcurrentHashMap<Long, DetectCache> detectCache = new ConcurrentHashMap<>();
    /** cues-i18n.json 内容缓存（mtime 失效） */
    private final ConcurrentHashMap<Long, I18nCache> i18nCache = new ConcurrentHashMap<>();

    private record DetectCache(String path, long mtime, String lang) {
    }

    private record I18nCache(String path, long mtime, Map<String, List<Cue>> data) {
    }

    public SubtitleI18nService(TaskService taskService, ProviderService providerService,
                               SettingsService settingsService, LlmClient llmClient, ObjectMapper om) {
        this.taskService = taskService;
        this.providerService = providerService;
        this.settingsService = settingsService;
        this.llmClient = llmClient;
        this.om = om;
        AtomicLong seq = new AtomicLong();
        this.batchPool = Executors.newFixedThreadPool(PARALLEL, r -> {
            Thread t = new Thread(r, "sub-i18n-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        this.jobPool = Executors.newFixedThreadPool(PARALLEL, r -> {
            Thread t = new Thread(r, "sub-i18n-job-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /** 查询状态：视频语言 + 已缓存译文 + 翻译中标志 */
    public SubtitleI18nVO state(long taskId) {
        String videoLang = detectVideoLang(taskId);
        Map<String, List<Cue>> data = loadI18n(taskId);
        Set<String> run = running.getOrDefault(taskId, Set.of());
        return new SubtitleI18nVO(videoLang, data.get("zh"), data.get("en"),
                run.contains("zh"), run.contains("en"), lastError.get(taskId));
    }

    /** 保存人工编辑后的译文（该语言整表覆盖写回 cues-i18n.json；翻译进行中拒绝，防异步完成后覆盖人工修改） */
    public void saveLang(long taskId, String lang, List<Cue> cues) {
        if (!"zh".equals(lang) && !"en".equals(lang)) {
            throw new BizException("不支持的字幕语言：" + lang);
        }
        if (cues == null) {
            throw new BizException("译文内容不能为空");
        }
        Set<String> run = running.getOrDefault(taskId, Set.of());
        if (run.contains(lang)) {
            throw new BizException("该语言字幕正在翻译中，请等翻译完成后再编辑");
        }
        try {
            mergeWrite(taskId, lang, cues);
        } catch (IOException e) {
            log.warn("字幕译文保存失败: taskId={} lang={}", taskId, lang, e);
            throw new BizException("译文保存失败，请重试");
        }
    }

    /**
     * 发起翻译（幂等）：已翻译/翻译中/目标语言即视频语言时直接返回；未配大模型供应商同步报错。
     */
    public void startTranslate(long userId, long taskId, String lang) {
        if (!"zh".equals(lang) && !"en".equals(lang)) {
            throw new BizException("不支持的字幕语言：" + lang);
        }
        if (lang.equals(detectVideoLang(taskId))) {
            return; // 视频本身就是该语言，原文即字幕
        }
        Map<String, List<Cue>> data = loadI18n(taskId);
        if (data.get(lang) != null || running.getOrDefault(taskId, Set.of()).contains(lang)) {
            return;
        }
        UserProvider p = providerService.active(userId, ProviderService.KIND_LLM);
        if (p == null) {
            throw new BizException("尚未启用大模型供应商，字幕翻译不可用（设置 → 供应商）");
        }
        // add 返回 false=同语言已在翻译中：检查与登记合一，堵并发触发（自动钩子+手动 POST 同时到）
        // 双跑同一翻译的 TOCTOU
        Set<String> run = running.computeIfAbsent(taskId, k -> ConcurrentHashMap.newKeySet());
        if (!run.add(lang)) {
            return;
        }
        lastError.remove(taskId);
        jobPool.submit(() -> {
            try {
                translateTask(taskId, userId, lang);
                lastError.remove(taskId);
            } catch (Exception e) {
                log.warn("字幕翻译失败: taskId={}, lang={}", taskId, lang, e);
                CacheGuard.clearIfOver(lastError, 1000);
                lastError.put(taskId, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            } finally {
                Set<String> set = running.get(taskId);
                if (set != null) {
                    set.remove(lang);
                    if (set.isEmpty()) {
                        running.remove(taskId, set);
                    }
                }
            }
        });
    }

    /**
     * 「视频加载双语字幕」自动预生成（流水线完成钩子调用，fire-and-forget）：
     * 开关开启且配了大模型时，预翻译视频语言之外的另一语言（en 视频→中文、zh 视频→英文），
     * 播放器开启双语即秒开。失败仅记日志/lastError，不影响任务状态。
     */
    public void autoGenerateForTask(com.vid2note.task.VideoTask task) {
        if (task == null) {
            return;
        }
        try {
            UserSetting setting = settingsService.loadSetting(task.getUserId());
            if (setting == null || setting.getBilingualSubAuto() == null || setting.getBilingualSubAuto() != 1) {
                return;
            }
            String videoLang = detectVideoLang(task.getId());
            if (videoLang == null) {
                return; // 无文稿（仅生成失败/上传音频无转写等）
            }
            String target = "zh".equals(videoLang) ? "en" : "zh";
            log.info("双语字幕自动预生成: taskId={}, videoLang={}, target={}", task.getId(), videoLang, target);
            startTranslate(task.getUserId(), task.getId(), target);
        } catch (BizException e) {
            log.info("双语字幕自动预生成跳过: taskId={}, {}", task.getId(), e.getMessage());
        } catch (Exception e) {
            log.warn("双语字幕自动预生成失败: taskId={}", task.getId(), e);
        }
    }

    /**
     * 平台素材双语预生成（2026-11-16）：上架/补齐时由员工额度调用，**不受**用户设置开关限制。
     * 目标语言=视频语言的另一语言（zh↔en）；无文稿/已是缓存/翻译中均幂等跳过。
     * 买家播放时只读 cues-i18n.json 缓存，不再消耗 AI 额度。
     */
    public void prepareForPlatformTask(com.vid2note.task.VideoTask task) {
        if (task == null) {
            return;
        }
        String videoLang = detectVideoLang(task.getId());
        if (videoLang == null) {
            log.info("平台双语预生成跳过（无文稿/语言未知）: taskId={}", task.getId());
            return;
        }
        String target = "zh".equals(videoLang) ? "en" : "zh";
        log.info("平台双语预生成: taskId={}, videoLang={}, target={}", task.getId(), videoLang, target);
        startTranslate(task.getUserId(), task.getId(), target);
    }

    /** 译文状态（管理端清单展示用）：视频语言 + 已缓存语言集合 + 翻译中集合 */
    public I18nStatus statusOf(long taskId) {
        String videoLang = detectVideoLang(taskId);
        Map<String, List<Cue>> data = loadI18n(taskId);
        Set<String> run = running.getOrDefault(taskId, Set.of());
        return new I18nStatus(videoLang, data.containsKey("zh"), data.containsKey("en"),
                run.contains("zh"), run.contains("en"));
    }

    /** 译文状态快照（admin 清单列：中/英/中英/—，翻译中标记） */
    public record I18nStatus(String videoLang, boolean hasZh, boolean hasEn,
                             boolean translatingZh, boolean translatingEn) {
    }

    /** 翻译整表：分批并行送 LLM，按 s/e 时间对齐原文写缓存 */
    private void translateTask(long taskId, long userId, String lang) throws Exception {
        List<Cue> cues = readCues(taskId);
        if (cues.isEmpty()) {
            throw new BizException("该任务没有文稿，无法翻译字幕");
        }
        UserProvider p = providerService.active(userId, ProviderService.KIND_LLM);
        UserSetting setting = settingsService.loadSetting(userId);
        boolean noThinking = setting != null && setting.getLlmNoThinking() != null && setting.getLlmNoThinking() == 1;
        String target = "zh".equals(lang) ? "简体中文" : "英文";
        com.vid2note.task.VideoTask task = taskService.getTaskEntity(taskId);
        String title = task == null ? "" : task.getTitle();

        List<List<Cue>> chunks = new ArrayList<>();
        for (int i = 0; i < cues.size(); i += CHUNK_SIZE) {
            chunks.add(cues.subList(i, Math.min(i + CHUNK_SIZE, cues.size())));
        }
        log.info("字幕翻译开始: taskId={}, lang={}, 共 {} 句 {} 批", taskId, lang, cues.size(), chunks.size());
        List<CompletableFuture<List<String>>> futures = new ArrayList<>();
        for (List<Cue> chunk : chunks) {
            futures.add(CompletableFuture.supplyAsync(() -> translateChunk(p, noThinking, target, title, chunk), batchPool));
        }
        List<String> translated = new ArrayList<>(cues.size());
        for (CompletableFuture<List<String>> f : futures) {
            translated.addAll(f.join());
        }
        // 过期防护：翻译期间文稿被重新生成（cue 数变化）→ 译文与文稿错位，作废弃用
        List<Cue> current = readCues(taskId);
        if (current.size() != cues.size()) {
            log.warn("字幕翻译期间文稿已变更（{}→{} 句），译文作废: taskId={}, lang={}",
                    cues.size(), current.size(), taskId, lang);
            throw new BizException("文稿已重新生成，本次译文作废");
        }
        List<Cue> out = new ArrayList<>(cues.size());
        for (int i = 0; i < cues.size(); i++) {
            Cue c = cues.get(i);
            String t = translated.get(i);
            out.add(new Cue(c.s(), c.e(), t == null || t.isBlank() ? c.t() : t));
        }
        mergeWrite(taskId, lang, out);
        log.info("字幕翻译完成: taskId={}, lang={}, {} 句", taskId, lang, out.size());
    }

    /** 翻译一批（30 句）：编号行送翻，主解析「序号|||译文」，兼容 JSON 数组与「序号. 译文」；
     *  解析不全重试一次，仍不全时够一半就用（缺行回退原文）——单批格式漂移不再整任务失败 */
    private List<String> translateChunk(UserProvider p, boolean noThinking, String target, String title, List<Cue> chunk) {
        StringBuilder user = new StringBuilder();
        if (title != null && !title.isBlank()) {
            user.append("视频标题：").append(title).append("\n\n");
        }
        for (int i = 0; i < chunk.size(); i++) {
            user.append(i + 1).append(". ").append(chunk.get(i).t().trim()).append('\n');
        }
            List<LlmClient.ChatMessage> msgs = List.of(
                    LlmClient.ChatMessage.system(SYS_PROMPT + "\n目标语言：" + target + "\n行数：" + chunk.size()),
                    LlmClient.ChatMessage.user(user.toString()));
        String lastRaw = null;
        List<String> best = null;
        int bestHits = 0;
        for (int attempt = 0; attempt < 2; attempt++) {
            String raw = callLlmWithRetry(p, noThinking, msgs);
            lastRaw = raw;
            List<String> byIdx = parseByIndex(raw, chunk.size());
            int hits = countNonBlank(byIdx);
            if (hits > bestHits) {
                best = byIdx;
                bestHits = hits;
            }
            if (bestHits >= chunk.size()) {
                return stripEchoNumbering(best);
            }
            // 兼容旧格式：严格 JSON 数组（行数一致）或「序号. 译文」逐行
            List<String> legacy = parseLines(raw, chunk.size());
            if (legacy == null) {
                legacy = parseNumbered(raw, chunk.size());
            }
            if (legacy != null) {
                return stripEchoNumbering(legacy);
            }
            log.warn("字幕翻译批次解析不全（{}/{} 行），重试: model={}", bestHits, chunk.size(), p.getModel());
        }
        if (bestHits >= Math.max(1, chunk.size() / 2)) {
            log.warn("字幕翻译批次部分成功（{}/{} 行，缺行回退原文）: model={}", bestHits, chunk.size(), p.getModel());
            return stripEchoNumbering(best);
        }
        log.warn("字幕翻译批次最终解析失败，原始返回: {}", snippet(lastRaw, 1200));
        throw new BizException("字幕翻译返回格式无法解析，请重试");
    }

    /** 「序号|||译文」行（竖线 2~3 个，兼容全角竖线与制表符） */
    private static final Pattern DELIM_LINE = Pattern.compile("^\\s*(\\d{1,4})\\s*(?:\\|{2,3}|\\t|=>|→)\\s*(.+?)\\s*$");

    /**
     * 主解析：按模型回显的输入编号取译文（返回长度恰为 expected，未解析到的行为 null 由调用方回退原文）。
     * 译文内部换行（下一行不以「序号|||」开头）并入上一条；容忍 ``` 围栏与前后杂文字。
     */
    static List<String> parseByIndex(String raw, int expected) {
        if (raw == null) {
            return null;
        }
        Map<Integer, StringBuilder> byIdx = new java.util.TreeMap<>();
        int last = -1;
        for (String line : raw.replace("```", "").split("\\R")) {
            String t = line.replace('｜', '|').trim();
            if (t.isEmpty()) {
                continue;
            }
            java.util.regex.Matcher m = DELIM_LINE.matcher(t);
            if (m.matches()) {
                int idx = Integer.parseInt(m.group(1));
                if (idx >= 1 && idx <= expected) {
                    byIdx.put(idx, new StringBuilder(m.group(2).trim()));
                    last = idx;
                }
                continue;
            }
            // 续行并入上一条（JSON 数组行/解释行除外）
            if (last > 0 && !t.startsWith("[") && !t.startsWith("{") && !t.startsWith("\"")) {
                StringBuilder sb = byIdx.get(last);
                if (sb == null) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(t);
            }
        }
        if (byIdx.isEmpty()) {
            return null;
        }
        List<String> out = new ArrayList<>(expected);
        for (int i = 1; i <= expected; i++) {
            StringBuilder sb = byIdx.get(i);
            out.add(sb == null || sb.length() == 0 ? null : sb.toString());
        }
        return out;
    }

    static int countNonBlank(List<String> lines) {
        if (lines == null) {
            return 0;
        }
        int n = 0;
        for (String l : lines) {
            if (l != null && !l.isBlank()) {
                n++;
            }
        }
        return n;
    }

    /** 输入编号回显（如 "1. 听众朋友们好。"）：模型把批内编号带进译文时按行位剥除，其余内容不动 */
    private static final Pattern ECHO_NUMBER = Pattern.compile("^\\s*(\\d{1,4})\\s*[.、)）:：]\\s*(.+)$");

    private List<String> stripEchoNumbering(List<String> lines) {
        List<String> out = new ArrayList<>(lines.size());
        for (int i = 0; i < lines.size(); i++) {
            String t = lines.get(i);
            if (t != null) {
                java.util.regex.Matcher m = ECHO_NUMBER.matcher(t.trim());
                if (m.matches() && Integer.parseInt(m.group(1)) == i + 1) {
                    t = m.group(2).trim();
                }
            }
            out.add(t);
        }
        return out;
    }

    /** 单批 LLM 调用带瞬时错误重试（长任务上百批，网络抖动/限流一次不应终止整个任务）；空返回同样重试 */
    private String callLlmWithRetry(UserProvider p, boolean noThinking, List<LlmClient.ChatMessage> msgs) {
        RuntimeException last = null;
        for (int call = 0; call < 3; call++) {
            if (call > 0) {
                try {
                    Thread.sleep(RetrySupport.linearDelayMs(call, 1500L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw last != null ? last : new BizException("字幕翻译被中断");
                }
            }
            try {
                String raw = llmClient.chatDirect(p.getBaseUrl(), providerService.decryptKey(p), p.getModel(), msgs, 16000, noThinking);
                if (raw != null && !raw.isBlank()) {
                    return raw;
                }
                // 思考型模型可能在网关上把 max_tokens 耗在思考段导致 content 为空：当作瞬时失败重试
                last = new BizException("LLM 返回为空");
                log.warn("字幕翻译批次 LLM 返回为空，重试({}/2): model={}", call + 1, p.getModel());
            } catch (RuntimeException e) {
                last = e;
                log.warn("字幕翻译批次 LLM 调用失败，重试({}/2): {}", call + 1, e.getMessage());
            }
        }
        throw last;
    }

    /** 从 LLM 返回中提取字符串数组（容忍 ```json 围栏与前后杂文字），长度不符返回 null */
    private List<String> parseLines(String raw, int expected) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        int start = s.indexOf('[');
        int end = s.lastIndexOf(']');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            JsonNode arr = om.readTree(s.substring(start, end + 1));
            if (!arr.isArray() || arr.size() != expected) {
                return null;
            }
            List<String> out = new ArrayList<>(expected);
            for (JsonNode n : arr) {
                out.add(n.asText(""));
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 兜底解析：模型忽略 JSON 要求时按「序号. 译文」逐行解析（与输入同编号）。
     * ≥90% 行可解析才接受，缺行补空（写回时回退原文）。
     */
    private List<String> parseNumbered(String raw, int expected) {
        if (raw == null) {
            return null;
        }
        Map<Integer, String> byIdx = new java.util.TreeMap<>();
        java.util.regex.Pattern p = Pattern.compile("^\\s*(\\d{1,4})\\s*[.、)）:：]\\s*(.+?)\\s*$");
        for (String line : raw.split("\\R")) {
            java.util.regex.Matcher m = p.matcher(line);
            if (m.matches()) {
                int idx = Integer.parseInt(m.group(1));
                if (idx >= 1 && idx <= expected) {
                    byIdx.putIfAbsent(idx, m.group(2));
                }
            }
        }
        if (byIdx.size() < Math.max(1, expected * 9 / 10)) {
            return null;
        }
        List<String> out = new ArrayList<>(expected);
        for (int i = 1; i <= expected; i++) {
            out.add(byIdx.get(i));
        }
        return out;
    }

    private String snippet(String s) {
        return snippet(s, 300);
    }

    private String snippet(String s, int max) {
        if (s == null) {
            return "null";
        }
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    /** 合并写入缓存文件（保留另一语言已有译文），临时文件原子替换 */
    private void mergeWrite(long taskId, String lang, List<Cue> list) throws IOException {
        Path dir = taskDirOf(taskId);
        Path target = dir.resolve("cues-i18n.json");
        synchronized (fileLocks.of(taskId)) {
            Map<String, List<Cue>> data = new ConcurrentHashMap<>(loadI18n(taskId));
            data.put(lang, list);
            Map<String, Object> out = new java.util.LinkedHashMap<>();
            out.put("zh", data.get("zh"));
            out.put("en", data.get("en"));
            Path tmp = dir.resolve("cues-i18n.json.tmp");
            Files.writeString(tmp, om.writeValueAsString(out));
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                try {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e2) {
                    Files.deleteIfExists(tmp); // 移动彻底失败时清掉 .tmp 残留
                    throw e2;
                }
            }
            i18nCache.remove(taskId); // 下次读取按新 mtime 重载
        }
        taskService.addArtifact(taskId, TaskArtifact.CUES_I18N, target.toString());
    }

    private Path taskDirOf(long taskId) {
        String cuesPath = taskService.artifactPathOf(taskId, TaskArtifact.CUES);
        if (cuesPath == null) {
            throw new BizException("该任务没有文稿，无法翻译字幕");
        }
        return Path.of(cuesPath).getParent();
    }

    private List<Cue> readCues(long taskId) {
        try {
            String cuesPath = taskService.artifactPathOf(taskId, TaskArtifact.CUES);
            if (cuesPath == null) {
                return List.of();
            }
            return om.readValue(Path.of(cuesPath).toFile(), new TypeReference<List<Cue>>() {
            });
        } catch (Exception e) {
            log.warn("cues.json 读取失败: taskId={}", taskId, e);
            return List.of();
        }
    }

    /** 视频语言检测：Han 占比高 → zh（日文假名/韩文谚文出现判非中文），否则 en；mtime 缓存 */
    private String detectVideoLang(long taskId) {
        String cuesPath = taskService.artifactPathOf(taskId, TaskArtifact.CUES);
        if (cuesPath == null) {
            return null;
        }
        long mtime;
        try {
            mtime = Files.getLastModifiedTime(Path.of(cuesPath)).toMillis();
        } catch (IOException e) {
            return null;
        }
        DetectCache c = detectCache.get(taskId);
        if (c != null && c.path().equals(cuesPath) && c.mtime() == mtime) {
            return c.lang();
        }
        String lang = detectLang(readCues(taskId));
        if (detectCache.size() > 2000) {
            detectCache.clear(); // 按任务无逐出的缓存护栏：任务反复删除新建后防无界增长（mtime 失效语义下清空安全）
        }
        detectCache.put(taskId, new DetectCache(cuesPath, mtime, lang));
        return lang;
    }

    /**
     * 语言检测（纯函数，LevelService 难度定级复用）：抽样 cue 判定 zh/en/ja/ko（#38 语言能力矩阵，2026-11-28）。
     * 判定顺序：假名占比 ≥0.1 → ja（日文汉字+假名混排，假名是判别性特征，优先于 Han 判定）；
     * 谚文占比 ≥0.1 → ko；Han 占比 ≥0.3 且无假名/谚文 → zh；否则 en。
     * 旧口径只回 zh/en——ja/ko 字幕会被误判成 en 跑 CEFR 判级（垃圾等级）+ 副字幕语言假设错乱。
     * 新语种（ja/ko）落 video_task.lang 后：LevelService 只对 en 定级自动跳过、VocabStep/ChunkStep
     * isEnglish 门控自动跳过、前端按 LANG_CAPS 隐藏英语特化件（utils/lang.ts 同阈值镜像）。
     */
    public static String detectLang(List<Cue> cues) {
        if (cues.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(cues.size(), DETECT_SAMPLE); i++) {
            sb.append(cues.get(i).t()).append(' ');
        }
        long han = 0;
        long kana = 0;
        long hangul = 0;
        long total = 0;
        for (int i = 0; i < sb.length(); ) {
            int cp = sb.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp)) {
                continue;
            }
            total++;
            if ((cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF)) {
                han++;
            } else if ((cp >= 0x3040 && cp <= 0x30FF) || (cp >= 0xFF66 && cp <= 0xFF9D)) {
                kana++; // 平/片假名 + 半角片假名
            } else if (cp >= 0xAC00 && cp <= 0xD7AF) {
                hangul++; // 谚文音节（U+AC00–D7AF）
            }
        }
        if (total == 0) {
            return null;
        }
        if ((double) kana / total >= 0.1) {
            return "ja";
        }
        if ((double) hangul / total >= 0.1) {
            return "ko";
        }
        return (double) han / total >= 0.3 ? "zh" : "en";
    }

    /** 读译文缓存（mtime 失效） */
    private Map<String, List<Cue>> loadI18n(long taskId) {
        String path = taskService.artifactPathOf(taskId, TaskArtifact.CUES_I18N);
        if (path == null) {
            i18nCache.remove(taskId);
            return Map.of();
        }
        long mtime;
        try {
            mtime = Files.getLastModifiedTime(Path.of(path)).toMillis();
        } catch (IOException e) {
            i18nCache.remove(taskId);
            return Map.of();
        }
        I18nCache c = i18nCache.get(taskId);
        if (c != null && c.path().equals(path) && c.mtime() == mtime) {
            return c.data();
        }
        try {
            JsonNode n = om.readTree(Path.of(path).toFile());
            Map<String, List<Cue>> data = new ConcurrentHashMap<>();
            for (String lang : List.of("zh", "en")) {
                List<Cue> list = om.convertValue(n.path(lang), new TypeReference<List<Cue>>() {
                });
                if (list != null && !list.isEmpty()) {
                    data.put(lang, stripEchoNumbers(list));
                }
            }
            if (i18nCache.size() > 500) {
                i18nCache.clear(); // 单条可达数 MB（整表双语 cue），护栏防长期运行内存爬升
            }
            i18nCache.put(taskId, new I18nCache(path, mtime, data));
            return data;
        } catch (Exception e) {
            log.warn("cues-i18n.json 读取失败: taskId={}", taskId, e);
            return Map.of();
        }
    }

    /**
     * 存量缓存归一：早期版本未剥模型回显的批内编号（译文以「行位. 」开头，如第 1 行「1. 听众朋友们好。」），
     * 读取时按批内行位（i % CHUNK_SIZE + 1）匹配剥除，免重译即可修复存量数据；与写入侧 stripEchoNumbering 同规则。
     */
    private List<Cue> stripEchoNumbers(List<Cue> list) {
        List<Cue> out = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            Cue c = list.get(i);
            String t = c.t();
            if (t != null) {
                java.util.regex.Matcher m = ECHO_NUMBER.matcher(t.trim());
                if (m.matches() && Integer.parseInt(m.group(1)) == i % CHUNK_SIZE + 1) {
                    t = m.group(2).trim();
                }
            }
            out.add(new Cue(c.s(), c.e(), t));
        }
        return out;
    }
}
