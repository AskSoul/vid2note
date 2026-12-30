package com.vid2note.pipeline;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.AtomicFiles;
import com.vid2note.llm.LlmClient;
import com.vid2note.task.ArtifactMetaSupport;
import com.vid2note.task.ContentRevision;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * 步骤5：导图（#107，2026-12-28 文稿直出）：
 * 由大模型直接基于 cues.json 的带时间戳文稿提炼关键词级思维导图大纲 JSON（MindmapPrompts + MindmapOutlineParser 校验清洗），
 * 写盘前经 MindmapTimeGrounder 用文稿做确定性时间锚点校验（不增加 LLM 调用），不依赖总结内容；
 * 独立路径文稿超模型上下文且已有总结时回退用总结生成；全文单次融合输出已生成 map.json 时本步自动跳过。
 * 失败不静默降级：写 map.error.json 记录原因并抛业务异常，播放器导图页签据此展示失败原因占位；
 * 成功写 map.json（根节点带 source=llm、sourceCuesRev=文稿指纹，节点带 ground 后的 t）并清理失败记录。
 */
@Component
@Order(50)
public class MindmapStep implements PipelineStep {

    private static final Logger log = LoggerFactory.getLogger(MindmapStep.class);
    private static final int MAX_ATTEMPTS = 2;

    /** 一次导图大纲请求的输入（文稿优先，溢出时回退总结时换 userInput） */
    private record OutlineRequest(String userInput, String title, List<Cue> cues, String cuesRev, double durationSec) {
    }

    private final LlmClient llmClient;
    private final ObjectMapper om;

    public MindmapStep(LlmClient llmClient, ObjectMapper om) {
        this.llmClient = llmClient;
        this.om = om;
    }

    @Override
    public String name() {
        return "mindmap";
    }

    @Override
    public boolean skip(TaskContext ctx) {
        // 显式重构：只有本次目标包含 mindmap 才执行；只重构文稿/总结不顺带生成导图
        if (ctx.regenScoped() && !ctx.regenWants("mindmap")) {
            return true;
        }
        // 导图依赖文稿（#107）：已有导图（含全文单次融合已生成）或缺少文稿时跳过
        if (ctx.ops().hasArtifact(TaskArtifact.MAP) || !ctx.ops().hasArtifact(TaskArtifact.CUES)) {
            return true;
        }
        // 非显式重构：仅生成文稿（noSummary）或未配置大模型时仍跳过导图（保持仅文稿能力，不把任务判失败）
        if (!ctx.regenScoped()) {
            TaskContext.LlmConfig llm = ctx.getLlm();
            return ctx.noSummary() || llm == null || !llm.configured();
        }
        return false;
    }

    @Override
    public void run(TaskContext ctx) throws IOException {
        ctx.checkCancelled();
        ctx.ops().status(TaskStatus.MINDMAPPING, 97, "正在生成导图…");
        Path dir = Path.of(ctx.getTask().getFileDir());
        try {
            String cuesPath = ctx.ops().artifactPath(TaskArtifact.CUES);
            if (cuesPath == null) {
                throw new BizException("缺少文稿，无法生成导图");
            }
            List<Cue> cues = readCues(cuesPath);
            // 全片仅一个说话人编号时不加「说话人N:」前缀（与总结同规则）
            String transcript = SummarizeStep.buildTranscript(cues, SummarizeStep.hasMultipleSpeakers(cues));
            String cuesRev = ContentRevision.of(rawText(cuesPath));
            double duration = cues.isEmpty() ? 0 : cues.get(cues.size() - 1).e();
            MindmapParser.Node tree = generate(ctx, cues, transcript, cuesRev, duration, summaryMd(ctx));
            writeMap(ctx, tree, om);
            ctx.ops().progress(99, "导图完成");
            log.info("导图完成: taskId={}, nodes={}, source=transcript", ctx.taskId(), countNodes(tree));
        } catch (TaskContext.CancelledException ce) {
            throw ce;
        } catch (Exception e) {
            String reason = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName() : e.getMessage();
            ArtifactMetaSupport.writeMapError(dir, reason);
            throw new BizException("导图生成失败：" + reason);
        }
    }

    /** 调 LLM 生成大纲：优先带时间戳文稿；文稿超模型上下文且存在总结时回退总结输入 */
    private MindmapParser.Node generate(TaskContext ctx, List<Cue> cues, String transcript, String cuesRev,
                                        double durationSec, String summaryMd) {
        TaskContext.LlmConfig llm = ctx.getLlm();
        if (llm == null || !llm.configured()) {
            throw new BizException("未配置大模型，无法生成导图（请先在设置→供应商板块配置并启用）");
        }
        String title = ctx.getTask().getTitle();
        String system = MindmapPrompts.OUTLINE_SYSTEM + "\n\n"
                + SummaryLanguageSupport.mindmapLanguageRule(ctx.getSetting());
        OutlineRequest primary = new OutlineRequest(MindmapPrompts.transcriptUser(title, transcript),
                title, cues, cuesRev, durationSec);
        try {
            return callOutline(ctx, llm, system, primary);
        } catch (ContextOverflow overflow) {
            if (summaryMd == null || summaryMd.isBlank()) {
                throw new BizException("文稿超出模型上下文，且没有可用的内容总结，无法生成导图");
            }
            log.warn("导图文稿超出模型上下文，回退用总结生成: taskId={}", ctx.taskId());
            OutlineRequest fallback = new OutlineRequest(MindmapPrompts.summaryUser(title, summaryMd),
                    title, cues, cuesRev, durationSec);
            try {
                return callOutline(ctx, llm, system, fallback);
            } catch (ContextOverflow again) {
                throw new BizException("文稿与总结均超出模型上下文，无法生成导图");
            }
        }
    }

    /** 调 LLM 生成大纲；截断时放大输出上限重试一次；上下文超限抛 ContextOverflow 供调用方回退总结 */
    private MindmapParser.Node callOutline(TaskContext ctx, TaskContext.LlmConfig llm, String system,
                                           OutlineRequest req) {
        List<LlmClient.ChatMessage> messages = List.of(
                LlmClient.ChatMessage.system(system),
                LlmClient.ChatMessage.user(req.userInput()));
        // 输出上限随输入长度放宽（不设内容约束；截断时下面再放大重试一次）
        int maxTokens = (int) Math.max(4096, Math.min(16384, req.userInput().length() * 2L));
        boolean noThinking = llm.noThinking();
        RuntimeException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            ctx.checkCancelled();
            try {
                LlmClient.ChatOutcome out = llmClient.chatDetailed(llm.baseUrl(), llm.apiKey(), llm.model(),
                        messages, maxTokens, noThinking);
                if (out.truncated()) {
                    last = new BizException("大模型输出被截断，导图内容不完整");
                    maxTokens = Math.min(32768, maxTokens * 2);
                    log.warn("LLM 导图输出截断（第 {} 次）: taskId={}, 下次 maxTokens={}", attempt, ctx.taskId(), maxTokens);
                    continue;
                }
                MindmapParser.Node tree = MindmapOutlineParser.parse(out.content(), req.title(),
                        req.cuesRev(), req.durationSec());
                if (tree != null) {
                    return MindmapTimeGrounder.ground(tree, req.cues(), req.durationSec());
                }
                last = new BizException("大模型返回的导图大纲格式无效");
            } catch (TaskContext.CancelledException ce) {
                throw ce;
            } catch (RuntimeException e) {
                if (SummaryFallbackSupport.isContextOverflow(e.getMessage())) {
                    throw new ContextOverflow(e);
                }
                last = e instanceof BizException be ? be
                        : new BizException(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                log.warn("LLM 导图生成失败（第 {} 次）: taskId={}, {}", attempt, ctx.taskId(), e.getMessage());
                if (noThinking) {
                    noThinking = false; // 禁思考参数可能不被模型支持：回退默认模式重试
                }
            }
        }
        throw last != null ? last : new BizException("导图生成失败");
    }

    private List<Cue> readCues(String path) {
        try {
            return om.readValue(Path.of(path).toFile(), new TypeReference<List<Cue>>() {
            });
        } catch (IOException e) {
            throw new IllegalStateException("cues.json 读取失败", e);
        }
    }

    private static String rawText(String path) {
        String raw = ArtifactMetaSupport.readFileString(path);
        return raw == null ? "" : raw;
    }

    private String summaryMd(TaskContext ctx) {
        String summaryPath = ctx.ops().artifactPath(TaskArtifact.SUMMARY);
        return summaryPath == null ? null : ArtifactMetaSupport.readFileString(summaryPath);
    }

    /** 写 map.json 并登记产物（独立导图路径与全文单次融合路径共用）；成功清理 map.error.json */
    static void writeMap(TaskContext ctx, MindmapParser.Node tree, ObjectMapper om) throws IOException {
        Path dir = Path.of(ctx.getTask().getFileDir());
        Path mapPath = dir.resolve("map.json");
        AtomicFiles.writeString(mapPath, om.writeValueAsString(tree));
        ArtifactMetaSupport.clearMapError(dir);
        ctx.ops().addArtifact(TaskArtifact.MAP, mapPath.toString());
    }

    private static int countNodes(MindmapParser.Node n) {
        int count = 1;
        for (MindmapParser.Node child : n.getChildren()) {
            count += countNodes(child);
        }
        return count;
    }

    /** 文稿/总结输入超出模型上下文（由 LLM 报错识别，用于独立导图路径回退总结） */
    private static final class ContextOverflow extends RuntimeException {
        ContextOverflow(Throwable cause) {
            super(cause == null ? "context overflow" : cause.getMessage(), cause);
        }
    }
}