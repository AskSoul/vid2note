package com.vid2note.pipeline;

import com.vid2note.asr.Cue;
import com.vid2note.llm.LlmClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 英文转写的中文碎片修复（2026-11-05 用户反馈）：豆包 Seed-ASR 是中英双语模型，对语速快/连读的英文
 * 偶发「部分片段输出中文」的语码转换幻觉（如 "link you去到文件夹， where…"——中文恰是该语音的语义翻译），
 * 英文稿里混进成段中文。修复 = LLM 后处理：检测「整体以拉丁字幕为主 + 少数 cue 含 CJK」的任务，
 * 仅把受影响 cue 的中文片段改写回说话人实际说出的英文（上下文参照），其余 cue 与时间轴/说话人逐字不动
 * （cue 数与顺序不变，句子下标零漂移）。尽力而为：LLM 未配置/调用失败/输出异常一律保留原文，不影响转写。
 */
@Component
public class TranscriptCjkFixer {

    private static final Logger log = LoggerFactory.getLogger(TranscriptCjkFixer.class);

    /** CJK 判定：平假名/片假名 + CJK 统一表意（含扩展 A）——豆包双语幻觉只可能出这两种 */
    private static final Pattern CJK = Pattern.compile("[\\u3040-\\u30ff\\u3400-\\u4dbf\\u4e00-\\u9fff]");
    /** 输出行「编号|||改写后的整句」 */
    private static final Pattern OUT_LINE = Pattern.compile("^\\s*(\\d{1,4})\\s*\\|\\|\\|\\s*(.+)$");

    /** 单次 LLM 调用最多修复的 cue 数（量级远超此值说明不是零星幻觉，按 40% 比例闸门兜住） */
    private static final int BATCH_SIZE = 30;
    /** 最多批次数（3 批 = 90 句），防长双语视频烧钱 */
    private static final int MAX_BATCHES = 3;

    private final LlmClient llmClient;

    public TranscriptCjkFixer(LlmClient llmClient) {
        this.llmClient = llmClient;
    }

    /**
     * 检测并修复；返回修复后的新列表（无污染/LLM 不可用/失败时原样返回）。
     * 触发条件：含 CJK 的 cue > 0 且 ≤ 总数 40%，且 ≥50% 的 cue 是无 CJK 的拉丁句（纯英文视频被零星污染）；
     * 中文/双语视频（拉丁句占比低）不动。
     */
    public List<Cue> fix(List<Cue> cues, TaskContext.LlmConfig llm, long taskId) {
        if (cues == null || cues.isEmpty() || llm == null || !llm.configured()) {
            return cues;
        }
        List<Integer> affected = new ArrayList<>();
        int latin = 0;
        for (int i = 0; i < cues.size(); i++) {
            Cue c = cues.get(i);
            if (c == null || c.t() == null || c.t().isBlank()) {
                continue;
            }
            boolean hasCjk = CJK.matcher(c.t()).find();
            if (hasCjk) {
                affected.add(i);
            } else if (c.t().matches(".*[A-Za-z].*")) {
                latin++;
            }
        }
        int total = cues.size();
        if (affected.isEmpty() || affected.size() > total * 0.4 || latin < total * 0.5) {
            return cues;
        }
        log.info("检测到英文文稿中文碎片: taskId={}, 受影响 {}/{} 句（拉丁句 {}），启动 LLM 修复",
                taskId, affected.size(), total, latin);

        List<Cue> out = new ArrayList<>(cues);
        int fixed = 0;
        int batches = 0;
        for (int start = 0; start < affected.size() && batches < MAX_BATCHES; start += BATCH_SIZE) {
            batches++;
            List<Integer> slice = affected.subList(start, Math.min(affected.size(), start + BATCH_SIZE));
            fixed += fixBatch(out, slice, llm, taskId);
        }
        log.info("中文碎片修复完成: taskId={}, 修复 {}/{} 句", taskId, fixed, affected.size());
        return out;
    }

    /**
     * 全角标点归一（无 LLM 依赖、无条件执行）：不含汉字的 cue（英文句）里，豆包会间歇输出全角句读
     * （实测 "…stored。" "…voiceover。"），英文字幕统一转半角；含汉字的中文句保留全角标点不动。
     */
    public static List<Cue> normalizeAsciiPunct(List<Cue> cues) {
        if (cues == null || cues.isEmpty()) {
            return cues;
        }
        List<Cue> out = new ArrayList<>(cues.size());
        for (Cue c : cues) {
            if (c == null || c.t() == null || CJK.matcher(c.t()).find()) {
                out.add(c);
                continue;
            }
            String t = c.t().replace('，', ',').replace('。', '.').replace('！', '!')
                    .replace('？', '?').replace('；', ';').replace('：', ':')
                    .replace('（', '(').replace('）', ')').replace('、', ',');
            out.add(t.equals(c.t()) ? c : new Cue(c.s(), c.e(), t, c.spk()));
        }
        return out;
    }

    /** 修复一批；返回成功改写的句数（输出不可用/含 CJK/长度异常的句保留原文） */
    private int fixBatch(List<Cue> cues, List<Integer> idxs, TaskContext.LlmConfig llm, long taskId) {
        StringBuilder req = new StringBuilder();
        for (int idx : idxs) {
            Cue c = cues.get(idx);
            String prev = idx > 0 ? cues.get(idx - 1).t() : "";
            String next = idx + 1 < cues.size() ? cues.get(idx + 1).t() : "";
            req.append("上一句：").append(prev.trim()).append('\n')
                    .append("编号 ").append(idx).append("|||").append(c.t().trim()).append('\n')
                    .append("下一句：").append(next.trim()).append("\n\n");
        }
        String resp;
        try {
            resp = llmClient.chat(llm.baseUrl(), llm.apiKey(), llm.model(), List.of(
                    LlmClient.ChatMessage.system("""
                            你是英文字幕校对器。视频原声是英文，语音识别模型把其中少数片段误写成了中文。
                            请把给定字幕中混入的中文片段改写回说话人实际说出的英文（结合上下文推断那段语音的英文原文，
                            保持口语风格），句中其余英文部分逐字保留，不增删信息、不合并或拆分句子、不改时间轴。
                            输出格式：每行「编号|||改写后的整句」，编号与输入一致，不要输出任何其他内容。
                            若某句没有中文，原样输出该句。"""),
                    LlmClient.ChatMessage.user(req.toString())), null);
        } catch (Exception e) {
            log.warn("中文碎片修复 LLM 调用失败（保留原文）: taskId={}, {}", taskId, e.getMessage());
            return 0;
        }
        Map<Integer, String> parsed = new HashMap<>();
        for (String line : resp.split("\\R+")) {
            Matcher m = OUT_LINE.matcher(line.trim());
            if (m.matches()) {
                parsed.put(Integer.parseInt(m.group(1)), m.group(2).trim());
            }
        }
        int fixed = 0;
        for (int idx : idxs) {
            String fixedText = parsed.get(idx);
            if (fixedText == null || fixedText.isBlank()) {
                continue;
            }
            Cue orig = cues.get(idx);
            // 全角标点随改写混入英文句（实测 "…stored。"）：英文字幕统一归半角
            fixedText = fixedText.replace('，', ',').replace('。', '.').replace('！', '!')
                    .replace('？', '?').replace('；', ';').replace('：', ':')
                    .replace('（', '(').replace('）', ')');
            // 保险校验：结果仍含 CJK（模型没改）或长度异常（被合并/篡改）→ 保留原文
            if (CJK.matcher(fixedText).find() || fixedText.length() > orig.t().length() * 4 + 40
                    || fixedText.length() < Math.max(2, orig.t().length() / 3)) {
                continue;
            }
            cues.set(idx, new Cue(orig.s(), orig.e(), fixedText, orig.spk()));
            fixed++;
        }
        return fixed;
    }
}
