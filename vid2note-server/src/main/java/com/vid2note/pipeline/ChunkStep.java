package com.vid2note.pipeline;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.llm.LlmClient;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 词块级高亮（P1 商品力）：LLM 对每句挑出值得学习的英文短语（固定搭配/动词短语/习语/地道表达）并标注级别，
 * 写 chunks.json 供文稿渲染分色（1=基础搭配蓝 / 2=进阶表达绿 / 3=高级地道红）。
 * 数据结构 {chunks:[{s:cue开始秒, items:[{w:短语原文, lv}]}]} 按 cue 对齐；
 * 渲染端按「词序列匹配」上色（短语在句词序列中找不到自然跳过）——对字幕编辑/译文覆盖/normalize 漂移免疫，
 * 因此服务端不做字符定位，只做基本清洗。
 * 生成开关（2026-11-17）：user_setting.chunk_annotation（默认开）控制流水线是否自动标注；
 * 关闭后显式请求（regen chunks / 播放器打开显示开关按需补标）经 forceChunks 仍生成。
 */
@Component
@Order(46)
public class ChunkStep implements PipelineStep {

    private static final Logger log = LoggerFactory.getLogger(ChunkStep.class);

    /** 单批交给 LLM 的句数（控制输出长度） */
    private static final int BATCH_SIZE = 30;
    /**
     * 单批输出预算（2026-12-07 实测调整：2500 → 6000）。
     *
     * ★为什么改：实测 max_tokens=2500 时，30 句批量**整批被截断成空输出**
     * （finish_reason=length，解析出 0 条短语）。用真实英文字幕 586 句实测：
     * 批量 30 撞 2500 → 20 批全空；把预算提到 8000 后同一批产出 176 条短语。
     * 单句输出约 25~45 token（含 4 个短语时更多），30 句峰值需求 3000~5000，
     * 取 6000 留安全余量。注意：max_tokens 只设输出上限、不改变计费（按实际生成量），
     * 设大不会变慢也不会多花钱。
     */
    private static final int MAX_TOKENS = 6000;
    /**
     * 撞预算后的降级重试：把这一批**对半劈开**再各跑一次（2026-12-07）。
     * 为什么不是整批翻倍重试（VocabStep 的做法）：整批翻倍可能又撞上限，
     * 而对半劈开后每批输出需求减半，通常一次就过；且只重试被截断的那批，不浪费其它批。
     */
    private static final int MIN_SPLIT_SIZE = 5;
    /** 每句最多输出的短语数（提示词约束，解析端再兜底截断） */
    private static final int MAX_PER_CUE = 4;

    private static final String SYSTEM_PROMPT = """
            你是英语教学助手。对给出的每句英文字幕，挑出值得学习的英文短语（固定搭配/动词短语/习语/地道表达），\
            并标注级别：1=基础常用搭配，2=进阶表达，3=高级地道用法（母语者常用但学习者不易掌握）。
            每行严格按此格式输出：编号|||短语1|||级别1|||短语2|||级别2
            其中「编号」=该句在下面列表里的序号数字（1、2、3…），不是文字「句号」；\
            短语必须是该句英文原文中的连续词序列（原样摘取，不改写、不翻译、不带标点结尾）；\
            该句不是英文、或没有值得输出的短语时，只输出序号加三个竖线；每句最多 4 个短语；\
            禁止输出格式以外的任何文字。""";

    private final LlmClient llmClient;
    private final ObjectMapper om;

    public ChunkStep(LlmClient llmClient, ObjectMapper om) {
        this.llmClient = llmClient;
        this.om = om;
    }

    @Override
    public String name() {
        return "chunks";
    }

    @Override
    public boolean skip(TaskContext ctx) {
        // 词块标注生成开关（2026-11-17，设置→大模型）：关闭后流水线不自动标注；
        // 显式请求（重新生成 chunks / 播放器打开显示开关按需补标）经 forceChunks 仍生成
        if (!ctx.chunkAnnotation() && !ctx.forceChunks()) {
            return true;
        }
        return ctx.getLlm() == null || !ctx.getLlm().configured()
                || ctx.ops().hasArtifact(TaskArtifact.CHUNKS) || !ctx.ops().hasArtifact(TaskArtifact.CUES);
    }

    @Override
    public void run(TaskContext ctx) throws IOException {
        ctx.checkCancelled();
        List<Cue> cues = om.readValue(Path.of(ctx.ops().artifactPath(TaskArtifact.CUES)).toFile(),
                new TypeReference<List<Cue>>() {
                });
        if (cues.isEmpty()) {
            return;
        }
        StringBuilder text = new StringBuilder();
        for (Cue c : cues) {
            text.append(c.t()).append(' ');
        }
        if (!isEnglish(text.toString())) {
            log.info("非英文字幕，跳过词块标注: taskId={}", ctx.taskId());
            return;
        }
        // 与 note 响应同口径 normalize（句卡显示的行）
        cues = TranscribeStep.normalize(cues);
        ctx.ops().status(TaskStatus.SUMMARIZING, 95, "标注词块表达…");

        TaskContext.LlmConfig llm = ctx.getLlm();
        Map<Integer, List<Map<String, Object>>> byCue = new LinkedHashMap<>();
        int done = 0;
        int truncatedBatches = 0;
        int emptyBatches = 0;
        for (int i = 0; i < cues.size(); i += BATCH_SIZE) {
            ctx.checkCancelled();
            int from = i;
            int to = Math.min(i + BATCH_SIZE, cues.size());
            BatchStat st = runBatch(llm, cues, from, to, byCue);
            if (st.truncated()) truncatedBatches++;
            if (st.empty()) emptyBatches++;
            done = to;
            ctx.ops().progress(95, "标注词块表达… " + done + "/" + cues.size());
        }
        if (byCue.isEmpty()) {
            // 2026-12-07 可诊断化：原来只打一句「结果为空」就 return，白跑的钱连原因都没留。
            // 现在把截断批数/空批数一起记下 —— 实测就是 max_tokens 撞上限导致整批吐空。
            log.warn("词块标注结果为空: taskId={}, cues={}, 截断批={}, 空批={}（若截断批>0，说明 max_tokens={} 仍偏小）",
                    ctx.taskId(), cues.size(), truncatedBatches, emptyBatches, MAX_TOKENS);
            return;
        }
        if (truncatedBatches > 0 || emptyBatches > 0) {
            log.info("词块标注完成（含降级）: taskId={}, 截断批={}, 空批={}", ctx.taskId(), truncatedBatches, emptyBatches);
        }
        List<Map<String, Object>> chunks = new ArrayList<>(byCue.size());
        for (Map.Entry<Integer, List<Map<String, Object>>> e : byCue.entrySet()) {
            Cue c = cues.get(e.getKey());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("s", c.s());
            row.put("items", e.getValue());
            chunks.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", 1);
        out.put("chunks", chunks);
        Path dir = Path.of(ctx.getTask().getFileDir());
        com.vid2note.common.util.AtomicFiles.writeString(dir.resolve("chunks.json"), om.writeValueAsString(out));
        ctx.ops().addArtifact(TaskArtifact.CHUNKS, dir.resolve("chunks.json").toString());
        ctx.ops().progress(97, "词块标注完成（" + chunks.size() + " 句）");
        log.info("词块标注完成: taskId={}, cues={}", ctx.taskId(), chunks.size());
    }

    /** 单批执行统计（供上层汇总日志/诊断用） */
    private record BatchStat(boolean truncated, boolean empty) {
    }

    /**
     * 跑一批（2026-12-07）：撞 max_tokens 截断时**把该批对半劈开重试**。
     *
     * 背景：原来单批 2500 预算被截断后，解析出 0 条还当成功返回，白跑 15 秒。
     * 现在用 chatDetailed 拿 finish_reason，length 时二分重试；劈到 MIN_SPLIT_SIZE 以下
     * 仍截断则接受部分结果（至少保住前半段的短语，比整批丢弃强）。
     *
     * @return 该批的截断/空结果状态（用于上层汇总）
     */
    private BatchStat runBatch(TaskContext.LlmConfig llm, List<Cue> cues, int from, int to,
                               Map<Integer, List<Map<String, Object>>> byCue) {
        StringBuilder user = new StringBuilder();
        for (int k = from; k < to; k++) {
            user.append(k + 1).append(". ")
                    .append(cues.get(k).t() == null ? "" : cues.get(k).t().trim()).append('\n');
        }
        List<LlmClient.ChatMessage> msgs = List.of(
                LlmClient.ChatMessage.system(SYSTEM_PROMPT),
                LlmClient.ChatMessage.user(user.toString()));

        // ★2026-12-07：词块标注**强制关思考**（不看用户全局开关 llm.noThinking）。
        // 实测（真实任务 988697，deepseek-v4.1-flash）：思考默认时单批 34~47 秒、常返回 0 字符、
        // max_tokens=6000 仍被截断——推理型模型的「思考」把输出预算吃光了。
        // 而词块标注是机械的抽取任务，不需要推理；关思考后同一批 20~29 秒且稳定出结果。
        // 不支持 thinking.type 参数的模型会报参数错误 → 捕获后降级为默认模式重试一次。
        LlmClient.ChatOutcome out;
        try {
            out = llmClient.chatDetailed(llm.baseUrl(), llm.apiKey(), llm.model(),
                    msgs, MAX_TOKENS, true);
        } catch (RuntimeException e) {
            // 降级：该模型不认 thinking 参数（LlmClient 注释约定的调用方职责）
            log.info("关思考参数不被支持，降级为默认模式重试: {}", e.getMessage());
            out = llmClient.chatDetailed(llm.baseUrl(), llm.apiKey(), llm.model(),
                    msgs, MAX_TOKENS, false);
        }
        String content = out.content();
        // 首批留样，便于诊断格式问题
        if (from == 0) {
            log.info("ChunkStep LLM 原始返回前 600 字符: {}（finish={}）",
                    content == null ? "null" : content.substring(0, Math.min(600, content.length())),
                    out.finishReason());
        }

        if (out.truncated() && to - from > MIN_SPLIT_SIZE) {
            // 防御性回滚：本分支走的是「截断→重试」，正常路径下本批还没被 parseLines 解析过
            // （解析在下面 208 行），所以这里是空操作；但若将来有人把解析提前到截断判断之前，
            // 不清就会把同一批短语写两遍（parseLines 对同 cue 是 append）。只清本批区间，其它批不受影响。
            for (int k = from; k < to; k++) {
                byCue.remove(k);
            }
            int mid = (from + to) / 2;
            log.warn("词块标注该批被截断，对半重试: cues {}-{} → {}-{} / {}-{}",
                    from + 1, to, from + 1, mid, mid + 1, to);
            BatchStat a = runBatch(llm, cues, from, mid, byCue);
            BatchStat b = runBatch(llm, cues, mid, to, byCue);
            // 半边若仍截断，向上报告（说明预算对半后还不够）
            return new BatchStat(a.truncated() || b.truncated(), a.empty() && b.empty());
        }

        int before = byCue.size();
        parseLines(content, from, to, byCue);
        boolean empty = content == null || content.isBlank() || byCue.size() == before;
        if (out.truncated()) {
            // 已劈到最小粒度仍被截断：接受截断内容里能解析出的部分（比丢光强），并记警告
            log.warn("词块标注该批已到最小粒度仍被截断，接受部分结果: cues {}-{}", from + 1, to);
        }
        return new BatchStat(out.truncated(), empty);
    }

    /**
     * 解析「编号|||短语|||级别|||短语|||级别…」行（参照双语字幕解析加固：编号对齐、缺级别默认 2、
     * 越界/畸形行丢弃，不整批失败；编号解析失败时按行序兜底对齐——模型漏输出编号时仍可用）。
     */
    private void parseLines(String content, int fromCue, int toCue, Map<Integer, List<Map<String, Object>>> byCue) {
        if (content == null || content.isBlank()) {
            return;
        }
        int lineSeq = 0;
        for (String line : content.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) {
                continue;
            }
            // 分隔符兼容 2+ 连续竖线（提示词统一 |||，模型偶发退化输出 || 也能解析；短语本身不含竖线）
            String[] parts = t.split("\\|{2,}");
            if (parts.length < 2) {
                continue;
            }
            int cueIdx;
            try {
                cueIdx = Integer.parseInt(parts[0].trim().replace(".", "")) - 1;
            } catch (NumberFormatException e) {
                cueIdx = fromCue + lineSeq; // 编号缺失/写成文字时按输出顺序对齐（模型按输入顺序输出）
            }
            lineSeq++;
            if (cueIdx < fromCue || cueIdx >= toCue) {
                continue;
            }
            List<Map<String, Object>> items = byCue.computeIfAbsent(cueIdx, k -> new ArrayList<>());
            // 短语/级别成对出现；模型少给末尾级别时默认 2
            for (int i = 1; i < parts.length && items.size() < MAX_PER_CUE; i += 2) {
                String phrase = parts[i].trim();
                int lv = 2;
                if (i + 1 < parts.length) {
                    try {
                        lv = Integer.parseInt(parts[i + 1].trim());
                    } catch (NumberFormatException e) {
                        lv = 2;
                    }
                }
                if (lv < 1 || lv > 3) {
                    lv = 2;
                }
                if (!isValidPhrase(phrase)) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("w", phrase);
                item.put("lv", lv);
                items.add(item);
            }
        }
    }

    /** 短语基本校验：2-80 字符、含英文字母、不含 CJK（混合字幕的中文句短语不属于英文词块高亮范围） */
    private static boolean isValidPhrase(String p) {
        if (p.length() < 2 || p.length() > 80) {
            return false;
        }
        boolean hasLetter = false;
        for (char c : p.toCharArray()) {
            if (c >= 0x4E00 && c <= 0x9FFF) {
                return false; // CJK
            }
            char lc = Character.toLowerCase(c);
            if (lc >= 'a' && lc <= 'z') {
                hasLetter = true;
            }
        }
        return hasLetter;
    }

    /** 英文判定（同 VocabStep 规则）：前 5000 字符 ASCII 字母占非空白字符比例 */
    private static boolean isEnglish(String text) {
        String s = text.length() > 5000 ? text.substring(0, 5000) : text;
        long letters = 0;
        long total = 0;
        for (char c : s.toCharArray()) {
            if (Character.isWhitespace(c)) {
                continue;
            }
            total++;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                letters++;
            }
        }
        return total > 0 && (double) letters / total > 0.6;
    }
}
