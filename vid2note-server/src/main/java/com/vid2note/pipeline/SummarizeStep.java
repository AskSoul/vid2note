package com.vid2note.pipeline;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.common.util.RetrySupport;
import com.vid2note.llm.LlmClient;
import com.vid2note.task.SummaryTemplate;
import com.vid2note.task.SummaryTemplateMapper;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 步骤4：AI 总结（F6）：OpenAI 兼容协议；失败重试 2 次。
 * 总结方式（设置 summaryMode）：full=全文单次（默认，整份文稿一次送模型，上下文超限/输出截断自动降级）；
 * chunked=分段摘要（始终 map-reduce，按 cue 行边界切段 + 相邻段重叠 2 行）。
 * 模板选择：任务 templateId → 标准总结 / 内置灵活总结 / 用户自定义模板（模板已删则回退标准总结）。
 * 未配置 LLM 时按 F2.3 允许「仅生成文稿」：跳过本步并提示，不判失败。
 */
@Component
@Order(40)
public class SummarizeStep implements PipelineStep {

    private static final Logger log = LoggerFactory.getLogger(SummarizeStep.class);
    private static final int MAX_ATTEMPTS = 3;
    /** 全文单次输出截断时的 max_tokens 阶梯：首次 null 用厂商默认（避免小输出上限模型直接 400） */
    private static final Integer[] FULL_MAX_TOKENS_LADDER = {null, 8192, 16384};

    /** 全文单次可降级为分段摘要的原因（写入 summary.meta.json 的 fallbackReason） */
    enum FallbackReason {
        CONTEXT_LENGTH("context_length", "文稿超出模型上下文，自动改用分段摘要…"),
        TRUNCATED("truncated", "全文总结输出被截断，自动改用分段摘要…");

        final String key;
        final String progressMessage;

        FallbackReason(String key, String progressMessage) {
            this.key = key;
            this.progressMessage = progressMessage;
        }
    }

    /** 全文单次路径抛出：由 run() 捕获后自动降级 map-reduce */
    static final class FallbackNeeded extends RuntimeException {
        final FallbackReason reason;

        FallbackNeeded(FallbackReason reason, Throwable cause) {
            super(cause == null ? reason.key : cause.getMessage(), cause);
            this.reason = reason;
        }
    }

    private final LlmClient llmClient;
    private final SummaryTemplateMapper templateMapper;
    private final ObjectMapper om;

    /** 一次总结运行的产物结果（含全文单次融合输出的导图树，null=未融合或融合导图无效） */
    private record SummaryOutcome(String summary, String usedMode, String fallbackReason,
                                  MindmapParser.Node fusedMap) {
    }

    /** 全文单次融合输出解析结果（summary 必非空；mapTree=null 时由独立 MindmapStep 兜底） */
    private record FusedResult(String summary, MindmapParser.Node mapTree) {
    }

    /** 总结提示词与定位/语言开关打包（避免超参数阈值） */
    private record SummaryRun(String systemPrompt, boolean tsRange, boolean hasSpeakers, String languageRule) {
    }

    /** 融合输出解析上下文（cues 时间校验 + 文稿指纹 + 时长 + 根标题） */
    private record FusedParseContext(List<Cue> cues, String cuesRev, double durationSec, String title) {
    }

    public SummarizeStep(LlmClient llmClient,
                         SummaryTemplateMapper templateMapper, ObjectMapper om) {
        this.llmClient = llmClient;
        this.templateMapper = templateMapper;
        this.om = om;
    }

    @Override
    public String name() {
        return "summarize";
    }

    @Override
    public boolean skip(TaskContext ctx) {
        // 显式重构：只有本次目标包含 summary 才执行（解耦后不再因为产物缺失顺带跑）
        if (ctx.regenScoped()) {
            return !ctx.regenWants("summary") || ctx.ops().hasArtifact(TaskArtifact.SUMMARY);
        }
        // 重新生成总结为显式请求，优先于「仅生成文稿」开关
        return (ctx.noSummary() && !ctx.forceSummary()) || ctx.ops().hasArtifact(TaskArtifact.SUMMARY);
    }

    @Override
    public void run(TaskContext ctx) {
        ctx.checkCancelled();
        TaskContext.LlmConfig llm = ctx.getLlm();
        if (llm == null || !llm.configured()) {
            // 未启用大模型供应商 → 仅生成文稿
            ctx.ops().progress(96, "未配置大模型，已跳过总结（可在「设置」中配置后重试任务）");
            return;
        }

        ctx.ops().status(TaskStatus.SUMMARIZING, 91, "正在生成总结…");
        List<Cue> cues = readCues(ctx.ops().artifactPath(TaskArtifact.CUES));
        boolean hasSpeakers = hasMultipleSpeakers(cues);
        String transcript = buildTranscript(cues, hasSpeakers);
        // 2026-12-28 #105：输出语言规则（第一语言 / 默认视频语言开关；模板明确指定语言时模板优先）
        String languageRule = SummaryLanguageSupport.outputLanguageRule(ctx.getSetting());
        String systemPrompt = systemPromptFor(ctx, languageRule);
        if (hasSpeakers) {
            systemPrompt += SummaryPrompts.SPEAKER_RULE;
        }
        // 2026-12-25：去掉按视频时长的字数硬配额，改为原则式目标/篇幅约束（所有模板/自定义模板共用）
        systemPrompt += "\n\n" + SummaryPrompts.qualityRule();
        boolean tsRange = ctx.summaryTsRange();

        SummaryRun run = new SummaryRun(systemPrompt, tsRange, hasSpeakers, languageRule);
        SummaryOutcome outcome = generateSummary(ctx, cues, transcript, run);
        // 2026-12-21：清理模型抄进小节标题的「（可选）」标记（提示词已去掉标记，这里对旧覆盖模板/模型惯性兜底）
        String summary = SummaryPrompts.cleanSummaryOutput(outcome.summary());

        Path dir = Path.of(ctx.getTask().getFileDir());
        try {
            com.vid2note.common.util.AtomicFiles.writeString(dir.resolve("summary.md"), summary);
        } catch (IOException e) {
            throw new IllegalStateException("总结写入失败", e);
        }
        ctx.ops().addArtifact(TaskArtifact.SUMMARY, dir.resolve("summary.md").toString());
        // 过期指纹 + 本次总结方式/降级原因（summary.meta.json，供过期提示与降级提示判定）
        com.vid2note.task.ArtifactMetaSupport.writeSummaryMeta(
                dir, ctx.ops().artifactPath(TaskArtifact.CUES), outcome.usedMode(), outcome.fallbackReason());
        boolean wroteMap = false;
        if (outcome.fusedMap() != null) {
            try {
                MindmapStep.writeMap(ctx, outcome.fusedMap(), om);
                wroteMap = true;
            } catch (IOException e) {
                log.warn("融合导图写盘失败，将由独立导图步骤兜底: taskId={}, {}", ctx.taskId(), e.getMessage());
            }
        }
        ctx.ops().progress(96, wroteMap ? "总结与导图完成" : "总结完成");
        log.info("总结完成: taskId={}, len={}, mode={}, fallback={}, fusedMap={}",
                ctx.taskId(), summary.length(), outcome.usedMode(), outcome.fallbackReason(), wroteMap);
    }

    /** 按总结方式与本次是否需要导图选择路径：分段/非融合走原流程；全文单次且同时需要总结+导图走融合输出 */
    private SummaryOutcome generateSummary(TaskContext ctx, List<Cue> cues, String transcript, SummaryRun run) {
        if (ctx.summaryChunked()) {
            return new SummaryOutcome(mapReduce(ctx, transcript, run.systemPrompt(), run.tsRange(),
                    run.hasSpeakers(), run.languageRule()), "chunked", null, null);
        }
        if (shouldFuseSummaryAndMap(ctx)) {
            String cuesPath = ctx.ops().artifactPath(TaskArtifact.CUES);
            String rawCues = com.vid2note.task.ArtifactMetaSupport.readFileString(cuesPath);
            String cuesRev = com.vid2note.task.ContentRevision.of(rawCues == null ? "" : rawCues);
            double duration = cues.isEmpty() ? 0 : cues.get(cues.size() - 1).e();
            try {
                FusedResult fr = summarizeFused(ctx, cues, transcript, run.systemPrompt(), cuesRev, duration);
                return new SummaryOutcome(fr.summary(), "full", null, fr.mapTree());
            } catch (FallbackNeeded fb) {
                return fallbackToChunked(ctx, transcript, run, fb);
            }
        }
        try {
            return new SummaryOutcome(summarizeFull(ctx, transcript, run.systemPrompt()), "full", null, null);
        } catch (FallbackNeeded fb) {
            return fallbackToChunked(ctx, transcript, run, fb);
        }
    }

    private SummaryOutcome fallbackToChunked(TaskContext ctx, String transcript, SummaryRun run, FallbackNeeded fb) {
        log.warn("全文总结自动降级分段摘要: taskId={}, reason={}, cause={}",
                ctx.taskId(), fb.reason.key, fb.getMessage());
        ctx.ops().progress(91, fb.reason.progressMessage);
        return new SummaryOutcome(mapReduce(ctx, transcript, run.systemPrompt(), run.tsRange(),
                run.hasSpeakers(), run.languageRule()), "chunked", fb.reason.key, null);
    }

    /** 全文单次融合条件：非分段摘要 + 本次同时需要总结与导图 + 导图尚未生成（显式只重构导图/只重构总结不融合） */
    private static boolean shouldFuseSummaryAndMap(TaskContext ctx) {
        if (ctx.summaryChunked()) {
            return false;
        }
        TaskContext.LlmConfig llm = ctx.getLlm();
        if (llm == null || !llm.configured()) {
            return false;
        }
        if (!ctx.ops().hasArtifact(TaskArtifact.CUES) || ctx.ops().hasArtifact(TaskArtifact.MAP)) {
            return false;
        }
        if (ctx.regenScoped()) {
            return ctx.regenWants("mindmap");
        }
        return !ctx.noSummary();
    }

    /** 全文单次融合：一次请求输出总结 + 分隔标记 + 导图 JSON；截断/格式/导图无效按规则保留总结或降级 */
    private FusedResult summarizeFused(TaskContext ctx, List<Cue> cues, String transcript, String systemPrompt,
                                       String cuesRev, double durationSec) {
        TaskContext.LlmConfig llm = ctx.getLlm();
        List<LlmClient.ChatMessage> messages = List.of(
                LlmClient.ChatMessage.system(systemPrompt + "\n\n" + MindmapPrompts.fusedMapRule()),
                LlmClient.ChatMessage.user("视频文稿：\n\n" + transcript));
        boolean noThinking = llm.noThinking();
        RuntimeException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            ctx.checkCancelled();
            try {
                FusedParseContext parseCtx = new FusedParseContext(cues, cuesRev, durationSec, ctx.getTask().getTitle());
                return runFusedLadder(ctx, messages, noThinking, transcript.length(), parseCtx);
            } catch (FallbackNeeded fb) {
                throw fb;
            } catch (RuntimeException e) {
                last = e;
                log.warn("LLM 调用失败（第 {} 次）: taskId={}, {}", attempt, ctx.taskId(), e.getMessage());
                if (noThinking) {
                    noThinking = false;
                    log.info("已回退为默认模式（禁思考参数可能不被模型支持）: taskId={}", ctx.taskId());
                    continue;
                }
                if (RetrySupport.hasMoreAttempts(attempt, MAX_ATTEMPTS)) {
                    backoff(attempt);
                }
            }
        }
        throw last;
    }

    /** 融合输出 max_tokens 按文稿长度估算（总结+导图），保留提升/截断检测；末档 null 兼容不接受显式上限的模型 */
    private FusedResult runFusedLadder(TaskContext ctx, List<LlmClient.ChatMessage> messages, boolean noThinking,
                                       int transcriptChars, FusedParseContext parseCtx) {
        TaskContext.LlmConfig llm = ctx.getLlm();
        for (Integer maxTokens : fusedLadder(estimateFusedMaxTokens(transcriptChars))) {
            ctx.checkCancelled();
            LlmClient.ChatOutcome out;
            try {
                out = llmClient.chatDetailed(llm.baseUrl(), llm.apiKey(), llm.model(), messages, maxTokens, noThinking);
            } catch (RuntimeException e) {
                String msg = e.getMessage();
                if (SummaryFallbackSupport.isContextOverflow(msg)) {
                    throw new FallbackNeeded(FallbackReason.CONTEXT_LENGTH, e);
                }
                if (maxTokens != null && SummaryFallbackSupport.isMaxTokensParamError(msg)) {
                    log.warn("融合输出 max_tokens 参数错误，尝试下一档: taskId={}, maxTokens={}",
                            ctx.taskId(), maxTokens);
                    continue;
                }
                throw e;
            }
            FusedResult parsed = parseFused(out.content(), out.truncated(), parseCtx);
            if (parsed != null) {
                return parsed;
            }
            log.warn("融合输出被截断且总结不完整(finish_reason=length): taskId={}, maxTokens={}",
                    ctx.taskId(), maxTokens);
        }
        throw new FallbackNeeded(FallbackReason.TRUNCATED, null);
    }

    /** 融合输出 max_tokens 估算：约 0.75×文稿字符数 + 2048，钳 4096~32768 */
    static int estimateFusedMaxTokens(int transcriptChars) {
        long est = Math.round(transcriptChars * 0.75) + 2048;
        return (int) Math.max(4096, Math.min(32768, est));
    }

    private static Integer[] fusedLadder(int estimate) {
        List<Integer> ladder = new ArrayList<>();
        ladder.add(estimate);
        int raised = Math.min(32768, Math.max(8192, estimate * 2));
        if (!ladder.contains(raised)) {
            ladder.add(raised);
        }
        ladder.add(null);
        return ladder.toArray(new Integer[0]);
    }

    /**
     * 解析融合输出：分隔标记前为总结 Markdown，之后为导图 JSON。
     * 总结完整（截断但分隔标记前非空、或无分隔标记且未截断的非空输出）时保留总结、导图返回 null 由独立步骤兜底；
     * 返回 null 表示总结不完整（被截断且无完整总结），由调用方提额重试/降级分段。
     */
    private static FusedResult parseFused(String content, boolean truncated, FusedParseContext pc) {
        String raw = content == null ? "" : content;
        int idx = raw.indexOf(MindmapPrompts.FUSED_MAP_DELIMITER);
        if (truncated) {
            if (idx < 0) {
                return null;
            }
            String summaryPart = raw.substring(0, idx).strip();
            return summaryPart.isEmpty() ? null : new FusedResult(summaryPart, null);
        }
        if (idx < 0) {
            String summary = raw.strip();
            return summary.isEmpty() ? null : new FusedResult(summary, null);
        }
        String summaryPart = raw.substring(0, idx).strip();
        if (summaryPart.isEmpty()) {
            return null;
        }
        String mapRaw = raw.substring(idx + MindmapPrompts.FUSED_MAP_DELIMITER.length()).strip();
        MindmapParser.Node tree = MindmapOutlineParser.parse(mapRaw, pc.title(), pc.cuesRev(), pc.durationSec());
        if (tree != null) {
            tree = MindmapTimeGrounder.ground(tree, pc.cues(), pc.durationSec());
        }
        return new FusedResult(summaryPart, tree);
    }

    /** 全文单次总结：整份带时间戳文稿一次送模型（不切段）；瞬态错误重试，截断提额，上下文/截断降级 */
    private String summarizeFull(TaskContext ctx, String transcript, String systemPrompt) {
        List<LlmClient.ChatMessage> messages = List.of(
                LlmClient.ChatMessage.system(systemPrompt),
                LlmClient.ChatMessage.user("视频文稿：\n\n" + transcript));
        boolean noThinking = ctx.getLlm().noThinking();
        RuntimeException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            ctx.checkCancelled();
            try {
                return runFullLadder(ctx, messages, noThinking);
            } catch (FallbackNeeded fb) {
                throw fb;
            } catch (RuntimeException e) {
                last = e;
                log.warn("LLM 调用失败（第 {} 次）: taskId={}, {}", attempt, ctx.taskId(), e.getMessage());
                if (noThinking) {
                    noThinking = false;
                    log.info("已回退为默认模式（禁思考参数可能不被模型支持）: taskId={}", ctx.taskId());
                    continue;
                }
                if (RetrySupport.hasMoreAttempts(attempt, MAX_ATTEMPTS)) {
                    backoff(attempt);
                }
            }
        }
        throw last;
    }

    /** 全文单次 max_tokens 阶梯：首次 null → 截断后 8192 → 16384；上下文超限/提额参数错误直接降级 */
    private String runFullLadder(TaskContext ctx, List<LlmClient.ChatMessage> messages, boolean noThinking) {
        TaskContext.LlmConfig llm = ctx.getLlm();
        for (Integer maxTokens : FULL_MAX_TOKENS_LADDER) {
            ctx.checkCancelled();
            LlmClient.ChatOutcome out;
            try {
                out = llmClient.chatDetailed(llm.baseUrl(), llm.apiKey(), llm.model(), messages, maxTokens, noThinking);
            } catch (RuntimeException e) {
                String msg = e.getMessage();
                if (SummaryFallbackSupport.isContextOverflow(msg)) {
                    throw new FallbackNeeded(FallbackReason.CONTEXT_LENGTH, e);
                }
                if (maxTokens != null && SummaryFallbackSupport.isMaxTokensParamError(msg)) {
                    throw new FallbackNeeded(FallbackReason.TRUNCATED, e);
                }
                throw e;
            }
            if (!out.truncated()) {
                return out.content();
            }
            log.warn("全文总结输出被截断(finish_reason=length): taskId={}, maxTokens={}", ctx.taskId(), maxTokens);
        }
        throw new FallbackNeeded(FallbackReason.TRUNCATED, null);
    }

    /** 瞬态错误指数退避 2s/8s（包内可见便于单测覆盖重试路径时不实际等待） */
    void backoff(int attempt) {
        try {
            Thread.sleep(RetrySupport.quadraticDelayMs(attempt, 2000L));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new com.vid2note.common.exception.BizException("处理被中断");
        }
    }

    /** map 阶段并发上限：分段之间完全独立，并行调用 LLM（段数少时按段数） */
    private static final int MAP_PARALLELISM = 4;

    /** 长文稿 map-reduce（F6.3）：每 8k 字分段摘要（并行）→ 汇总成最终总结（map/reduce/批压缩均带输出语言规则） */
    private String mapReduce(TaskContext ctx, String transcript, String systemPrompt, boolean tsRange,
                             boolean hasSpeakers, String languageRule) {
        List<TranscriptChunker.Chunk> chunks = TranscriptChunker.split(
                transcript, SummaryPrompts.CHUNK_SIZE, SummaryPrompts.CHUNK_OVERLAP_LINES);
        if (chunks.isEmpty()) {
            return chatWithRetry(ctx, List.of(
                    LlmClient.ChatMessage.system(systemPrompt),
                    LlmClient.ChatMessage.user("视频文稿：\n\n" + transcript)));
        }
        ctx.ops().progress(91, "分段摘要 0/" + chunks.size() + "…");

        ExecutorService mapPool = Executors.newFixedThreadPool(
                Math.min(chunks.size(), MAP_PARALLELISM), r -> {
                    Thread t = new Thread(r, "llm-map");
                    t.setDaemon(true);
                    return t;
                });
        List<String> parts;
        try {
            AtomicInteger done = new AtomicInteger();
            List<CompletableFuture<String>> futures = new ArrayList<>();
            for (int i = 0; i < chunks.size(); i++) {
                TranscriptChunker.Chunk chunk = chunks.get(i);
                futures.add(CompletableFuture.supplyAsync(() -> chatWithRetry(ctx, List.of(
                        LlmClient.ChatMessage.system(SummaryPrompts.chunkSystemPrompt(tsRange, hasSpeakers, languageRule)),
                        LlmClient.ChatMessage.user(SummaryPrompts.chunkUserPrompt(
                                chunk.index(), chunk.total(), chunk.startLabel(), chunk.endLabel(), chunk.text(), tsRange)))),
                        mapPool).thenApply(part -> {
                            int d = done.incrementAndGet();
                            ctx.ops().progress(91 + (int) (4.0 * d / chunks.size()),
                                    "分段摘要 " + d + "/" + chunks.size() + "…");
                            return part;
                        }));
            }
            parts = joinInOrder(futures, ctx);
        } finally {
            mapPool.shutdownNow();
        }

        StringBuilder merged = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            merged.append("【第 ").append(i + 1).append("/").append(chunks.size()).append(" 段要点】\n")
                    .append(parts.get(i)).append("\n\n");
        }
        ctx.ops().progress(95, "汇总最终总结…");
        // #15（2026-11-17）长视频 reduce 输入超限：988409（3.36h/40 段）实测合并要点 ~80k 字，reduce 输出撞
        // 模型输出上限被截断（summary.md 止于 [1:29:02]，后半程整段缺失，导图随之不完整）。
        // 修法=分层 reduce：合并要点超过阈值时按批（每批 ≤12k 字）先压缩成精炼要点（保留时间标记），
        // 最终 reduce 输入收敛到阈值内再汇总，输出不再被输出上限截断。
        if (merged.length() <= REDUCE_INPUT_LIMIT) {
            return chatWithRetry(ctx, List.of(
                    LlmClient.ChatMessage.system(systemPrompt),
                    LlmClient.ChatMessage.user(SummaryPrompts.reduceUserPrefix(tsRange) + merged)));
        }
        List<String> batches = splitChunks(merged.toString(), REDUCE_BATCH_CHARS);
        log.info("总结分层 reduce: taskId={}, mergedChars={}, batches={}", ctx.taskId(), merged.length(), batches.size());
        List<String> compressed = new ArrayList<>();
        for (int b = 0; b < batches.size(); b++) {
            ctx.ops().progress(95, "要点压缩 " + (b + 1) + "/" + batches.size() + "…");
            compressed.add(chatWithRetry(ctx, List.of(
                    LlmClient.ChatMessage.system(SummaryPrompts.reduceCompressSystem(languageRule)),
                    LlmClient.ChatMessage.user("以下是长视频分段要点汇总的第 " + (b + 1) + "/" + batches.size()
                            + " 批。请整理为精炼的要点提纲（保留原要点的主题分组/标题层级，主题内以 - 列出要点；合并同主题、删除次要细节和重复项，保留重要结论与关键依据；"
                            + "有几条重要的就写几条，不预设条数，不把多级主题压平成单层列表；保留每条要点末尾的时间标记原样，禁止编造）：\n\n" + batches.get(b)))));
        }
        StringBuilder reduced = new StringBuilder();
        for (int b = 0; b < compressed.size(); b++) {
            reduced.append("【第 ").append(b + 1).append("/").append(batches.size()).append(" 部分要点】\n")
                    .append(compressed.get(b)).append("\n\n");
        }
        log.info("总结分层 reduce 完成: taskId={}, compressedChars={}", ctx.taskId(), reduced.length());
        return chatWithRetry(ctx, List.of(
                LlmClient.ChatMessage.system(systemPrompt),
                LlmClient.ChatMessage.user(SummaryPrompts.reduceUserPrefix(tsRange) + reduced)));
    }

    /** reduce 输入阈值（#15）：超过则分层压缩；单批压缩输入字符数 */
    private static final int REDUCE_INPUT_LIMIT = 24_000;
    private static final int REDUCE_BATCH_CHARS = 12_000;

    /**
     * 按任务模板决定总结系统提示词：
     * templateId=-1 → 内置灵活总结；>0 → 用户自定义模板（拼接基础约束）；
     * null/模板已删/已下线(-2/-3) → 标准总结。
     * 内置两种模板的结构文案可被用户在设置→总结模板中修改（存 user_setting，NULL=内置文案）；
     * tsRange=总结定位时间戳格式（用户设置，单点/时间段），由 SummaryPrompts 统一拼接在提示词末尾。
     */
    private String systemPromptFor(TaskContext ctx, String languageRule) {
        boolean tsRange = ctx.summaryTsRange();
        Long tid = ctx.getTask().getTemplateId();
        if (tid != null && tid == SummaryPrompts.FLEXIBLE_TEMPLATE_ID) {
            return SummaryPrompts.flexibleSystem(ctx.summaryFlexibleTpl(), tsRange, languageRule);
        }
        if (tid != null && tid > 0) {
            SummaryTemplate t = templateMapper.selectById(tid);
            if (t != null && t.getUserId().equals(ctx.getTask().getUserId()) && t.getContent() != null
                    && !t.getContent().isBlank()) {
                return SummaryPrompts.customSystem(t.getContent(), tsRange, languageRule);
            }
            log.warn("总结模板不存在或已失效，回退标准总结: taskId={}, templateId={}", ctx.taskId(), tid);
        }
        return SummaryPrompts.system(ctx.summaryDefaultTpl(), tsRange, languageRule);
    }

    /** 按提交顺序收集结果；任一段失败/取消时快速抛出（其余由 shutdownNow 收尾） */
    private List<String> joinInOrder(List<CompletableFuture<String>> futures, TaskContext ctx) {
        List<String> out = new ArrayList<>(futures.size());
        try {
            for (CompletableFuture<String> f : futures) {
                out.add(f.join());
            }
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof TaskContext.CancelledException ce) {
                throw ce;
            }
            throw (e.getCause() instanceof RuntimeException re) ? re : e;
        }
        return out;
    }

    private String chatWithRetry(TaskContext ctx, List<LlmClient.ChatMessage> messages) {
        TaskContext.LlmConfig llm = ctx.getLlm();
        String baseUrl = llm.baseUrl();
        String model = llm.model();
        // 用户开关：禁用深度思考提效；模型不支持该参数时自动降级为默认调用
        boolean noThinking = llm.noThinking();
        RuntimeException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            ctx.checkCancelled();
            try {
                return llmClient.chatDirect(baseUrl, llm.apiKey(), model, messages, null, noThinking);
            } catch (RuntimeException e) {
                last = e;
                log.warn("LLM 调用失败（第 {} 次）: taskId={}, {}", attempt, ctx.taskId(), e.getMessage());
                if (noThinking) {
                    noThinking = false;
                    log.info("已回退为默认模式（禁思考参数可能不被模型支持）: taskId={}", ctx.taskId());
                    continue;
                }
                if (RetrySupport.hasMoreAttempts(attempt, MAX_ATTEMPTS)) {
                    backoff(attempt); // 指数退避 2s/8s
                }
            }
        }
        throw last;
    }

    /** 读取 cues.json（缺产物抛业务异常） */
    private List<Cue> readCues(String cuesPath) {
        if (cuesPath == null) {
            throw new com.vid2note.common.exception.BizException("缺少转写产物，无法总结");
        }
        try {
            return om.readValue(Path.of(cuesPath).toFile(), new TypeReference<List<Cue>>() {
            });
        } catch (IOException e) {
            throw new IllegalStateException("cues.json 读取失败", e);
        }
    }

    /** 说话人分离有效（≥2 个不同编号）才加「说话人N:」前缀与归属规则（单人视频不加） */
    static boolean hasMultipleSpeakers(List<Cue> cues) {
        java.util.Set<Integer> distinctSpks = new java.util.HashSet<>();
        for (Cue c : cues) {
            if (c.spk() != null) distinctSpks.add(c.spk());
        }
        return distinctSpks.size() >= 2;
    }

    /** 把 cues 拼成提示词用的文稿：每行行首带 [分:秒]（视频 ≥1 小时用 [时:分:秒]）时间标记，
     *  供模型在总结要点/导图节点末尾引用（总结定位与导图时间锚点来源）。
     *  说话人分离有效（≥2 个不同编号）的任务每行还带「说话人N:」前缀，供模型区分不同发言人的观点归属。 */
    static String buildTranscript(List<Cue> cues, boolean withSpeakers) {
        boolean longVideo = !cues.isEmpty() && cues.get(cues.size() - 1).e() >= 3600;
        StringBuilder sb = new StringBuilder();
        for (Cue c : cues) {
            sb.append('[').append(timeLabel(c.s(), longVideo)).append("] ");
            if (withSpeakers && c.spk() != null) {
                sb.append("说话人").append(c.spk() + 1).append(": ");
            }
            sb.append(c.t()).append('\n');
        }
        return sb.toString();
    }

    /** 时间标记文本：longVideo（视频 ≥1 小时）用 h:mm:ss，否则 mm:ss */
    static String timeLabel(double sec, boolean longVideo) {
        int total = (int) Math.max(0, Math.floor(sec));
        int h = total / 3600;
        int m = (total % 3600) / 60;
        int s = total % 60;
        return longVideo ? String.format("%d:%02d:%02d", h, m, s) : String.format("%d:%02d", m, s);
    }

    static List<String> splitChunks(String text, int size) {
        List<String> chunks = new ArrayList<>();
        for (int i = 0; i < text.length(); i += size) {
            chunks.add(text.substring(i, Math.min(text.length(), i + size)));
        }
        return chunks;
    }
}
