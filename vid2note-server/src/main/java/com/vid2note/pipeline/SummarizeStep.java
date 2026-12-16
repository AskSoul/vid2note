package com.vid2note.pipeline;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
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
 * 步骤4：AI 总结（F6）：OpenAI 兼容协议；长文稿 map-reduce；失败重试 2 次。
 * 模板选择：任务 templateId → 默认五段 / 内置内容总结 / 内置灵活总结 / 用户自定义模板（模板已删则回退默认）。
 * 未配置 LLM 时按 F2.3 允许「仅生成文稿」：跳过本步并提示，不判失败。
 */
@Component
@Order(40)
public class SummarizeStep implements PipelineStep {

    private static final Logger log = LoggerFactory.getLogger(SummarizeStep.class);
    private static final int MAX_ATTEMPTS = 3;

    private final LlmClient llmClient;
    private final SummaryTemplateMapper templateMapper;
    private final ObjectMapper om;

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
        // 全片只有一个说话人编号时不加「说话人N:」前缀与归属规则（2026-11-04 真机反馈：单人视频满屏
        // 「说话人1」没有信息量）——与前端徽标同规则：仅存在 ≥2 个不同编号才视为有效分离
        java.util.Set<Integer> distinctSpks = new java.util.HashSet<>();
        for (Cue c : cues) {
            if (c.spk() != null) distinctSpks.add(c.spk());
        }
        boolean hasSpeakers = distinctSpks.size() >= 2;
        String transcript = buildTranscript(cues, hasSpeakers);
        String systemPrompt = systemPromptFor(ctx);
        if (hasSpeakers) {
            systemPrompt += SummaryPrompts.SPEAKER_RULE;
        }
        // 总结定位时间戳格式（用户设置：单点 / 时间段），决定提示词要求的时间标记写法
        boolean tsRange = ctx.summaryTsRange();

        String summary;
        if (transcript.length() <= SummaryPrompts.LONG_THRESHOLD) {
            summary = chatWithRetry(ctx, List.of(
                    LlmClient.ChatMessage.system(systemPrompt),
                    LlmClient.ChatMessage.user("视频文稿：\n\n" + transcript)));
        } else {
            summary = mapReduce(ctx, transcript, systemPrompt, tsRange, hasSpeakers);
        }

        Path dir = Path.of(ctx.getTask().getFileDir());
        try {
            com.vid2note.common.util.AtomicFiles.writeString(dir.resolve("summary.md"), summary);
        } catch (IOException e) {
            throw new IllegalStateException("总结写入失败", e);
        }
        ctx.ops().addArtifact(TaskArtifact.SUMMARY, dir.resolve("summary.md").toString());
        ctx.ops().progress(96, "总结完成");
        log.info("总结完成: taskId={}, len={}", ctx.taskId(), summary.length());
    }

    /** map 阶段并发上限：分段之间完全独立，并行调用 LLM（段数少时按段数） */
    private static final int MAP_PARALLELISM = 4;

    /** 长文稿 map-reduce（F6.3）：每 8k 字分段摘要（并行）→ 汇总成最终总结 */
    private String mapReduce(TaskContext ctx, String transcript, String systemPrompt, boolean tsRange,
                             boolean hasSpeakers) {
        List<String> chunks = splitChunks(transcript, SummaryPrompts.CHUNK_SIZE);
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
                int index = i;
                futures.add(CompletableFuture.supplyAsync(() -> chatWithRetry(ctx, List.of(
                        LlmClient.ChatMessage.system(
                                "你是专业的视频笔记助手。请忠实提炼给定文稿段落的要点，每条以 - 开头，禁止编造。"
                                        + "每条要点末尾附上该内容在本段中对应的时间标记（"
                                        + (tsRange ? "格式 [起始-结束] 或 [时:分:秒-时:分:秒]" : "格式 [分:秒] 或 [时:分:秒]")
                                        + "，只取文稿行首的时间标记，不得编造）。"
                                        + (hasSpeakers ? "\n要点中涉及不同发言人的观点时，注明是哪位发言人（按文稿行首的「说话人N:」标记）。" : "")),
                        LlmClient.ChatMessage.user(SummaryPrompts.chunkUserPrompt(index + 1, chunks.size(), chunks.get(index), tsRange)))),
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
                    LlmClient.ChatMessage.system(REDUCE_COMPRESS_SYSTEM),
                    LlmClient.ChatMessage.user("以下是长视频分段要点汇总的第 " + (b + 1) + "/" + batches.size()
                            + " 批。请压缩为更精炼的要点列表（每条以 - 开头，合并同主题，"
                            + "保留每条要点末尾的时间标记原样，禁止编造，压缩到原文的 1/3 以内）：\n\n" + batches.get(b)))));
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

    /** 批内要点压缩提示（#15 分层 reduce）：保留时间标记原样，只输出要点列表 */
    private static final String REDUCE_COMPRESS_SYSTEM = "你是专业的视频笔记助手。把给定的一批视频分段要点压缩为更精炼的要点列表：每条以 - 开头，合并同主题条目，逐条保留末尾的时间标记（原样照抄，不得改动或编造时间），只输出要点列表本身，禁止任何其他文字。";

    /**
     * 按任务模板决定总结系统提示词：
     * templateId=-1 → 内置灵活总结；-2 → 内置内容总结；>0 → 用户自定义模板（拼接基础约束）；
     * null/模板已删 → 默认五段模板。
     * 内置三种模板的结构文案可被用户在设置→总结模板中修改（存 user_setting，NULL=内置文案）；
     * tsRange=总结定位时间戳格式（用户设置，单点/时间段），由 SummaryPrompts 统一拼接在提示词末尾。
     */
    private String systemPromptFor(TaskContext ctx) {
        boolean tsRange = ctx.summaryTsRange();
        Long tid = ctx.getTask().getTemplateId();
        if (tid != null && tid == SummaryPrompts.FLEXIBLE_TEMPLATE_ID) {
            return SummaryPrompts.flexibleSystem(ctx.summaryFlexibleTpl(), tsRange);
        }
        if (tid != null && tid == SummaryPrompts.CONTENT_TEMPLATE_ID) {
            return SummaryPrompts.contentSystem(ctx.summaryContentTpl(), tsRange);
        }
        if (tid != null && tid > 0) {
            SummaryTemplate t = templateMapper.selectById(tid);
            if (t != null && t.getUserId().equals(ctx.getTask().getUserId()) && t.getContent() != null
                    && !t.getContent().isBlank()) {
                return SummaryPrompts.customSystem(t.getContent(), tsRange);
            }
            log.warn("总结模板不存在或已失效，回退默认模板: taskId={}, templateId={}", ctx.taskId(), tid);
        }
        return SummaryPrompts.system(ctx.summaryDefaultTpl(), tsRange);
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
                if (attempt < MAX_ATTEMPTS) {
                    try {
                        Thread.sleep(2000L * attempt * attempt); // 指数退避 2s/8s
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new com.vid2note.common.exception.BizException("处理被中断");
                    }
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

    /** 把 cues 拼成提示词用的文稿：每行行首带 [分:秒]（视频 ≥1 小时用 [时:分:秒]）时间标记，
     *  供模型在总结要点末尾引用（总结定位的时间戳来源）。
     *  说话人分离有效（≥2 个不同编号）的任务每行还带「说话人N:」前缀，供模型区分不同发言人的观点归属。 */
    private String buildTranscript(List<Cue> cues, boolean withSpeakers) {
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
