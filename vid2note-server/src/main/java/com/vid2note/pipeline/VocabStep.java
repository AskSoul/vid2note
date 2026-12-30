package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.learn.JaText;
import com.vid2note.learn.SubtitleI18nService;
import com.vid2note.learn.dto.DictVO;
import com.vid2note.llm.LlmClient;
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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 步骤4.5：预生成视频词汇表（语言学习模式）。
 * 英文：把字幕词频表分批交给 LLM 生成「词头+原形+音标+中文释义」（词典库优先，LLM 补齐）；
 * 日语（#38 日语试点 2026-12-15）：Kuromoji 取内容词（词典形）+ 假名读音，交 LLM 生成日汉词条
 * （reading 复用 uk 字段，前端按日语显示「读音」）。
 * 写入 vocab.json 供 词汇页 与 查词缓存 使用（查词命中即免实时调用）；其他语言跳过。
 */
@Component
@Order(45)
public class VocabStep implements PipelineStep {

    private static final Logger log = LoggerFactory.getLogger(VocabStep.class);

    /** 单批交给 LLM 的词数（控制输出长度，防止截断） */
    private static final int BATCH_SIZE = 50;
    /**
     * 词汇表收录上限（按出现次数取前 N）。2026-11-17 #12：800→1500——长视频独立词多，
     * 800 截断把出现 5~8 次的中频词挤出收录（且挖空豁免按 count≥3 口径不自洽：被截断的反复出现词反被遮住）；
     * 内置 ECDICT 后释义秒级命中，扩容边际成本仅 vocab.json 体积与词汇页渲染体量。独立词 ≤1500 全收、封顶 1500。
     */
    private static final int MAX_WORDS = 1500;
    /** 生成词汇表前词汇缓存的 prompt 词汇数下限：太少不值得生成 */
    private static final int MIN_DISTINCT_WORDS = 15;
    /** 文本英文占比阈值（ASCII 字母 / 非空白字符） */
    private static final double EN_RATIO = 0.6;

    private static final String SYSTEM_PROMPT = """
            你是英汉词典编纂助手。给出一批英文单词（附出现次数），为每个词生成词典条目，输出严格的 JSON 数组，\
            禁止输出 JSON 以外的任何文字（包括 markdown 代码块围栏），数组元素格式：
            {"word":"给出的单词原样","lemma":"词典原形（已是原形则与 word 相同）",\
            "uk":"英式音标（不含斜杠，无则空串）","us":"美式音标（不含斜杠，无则空串）",\
            "senses":[{"pos":"词性缩写如 n./v./adj.","def":"中文释义"}]}
            要求：输入里的每个单词都必须有对应条目（word 字段与输入完全一致）；\
            释义风格参考牛津高阶双解的简洁措辞，senses 按常用度排序，最多 2 条。""";

    /** 日语词表提示词（#38）：输入为词典形+假名读音+出现次数；reading 用平假名，释义用简体中文 */
    private static final String SYSTEM_PROMPT_JA = """
            你是日汉词典编纂助手。给出一批日语词（词典形，附平假名读音与出现次数），为每个词生成词典条目，\
            输出严格的 JSON 数组，禁止输出 JSON 以外的任何文字（包括 markdown 代码块围栏），数组元素格式：
            {"word":"给出的词原样","lemma":"词典形（与 word 相同即可）",\
            "reading":"平假名读音（用输入给出的读音，没有则按词典补全）",\
            "senses":[{"pos":"词性（名詞/動詞/形容詞/副詞）","def":"简体中文释义"}]}
            要求：输入里的每个词都必须有对应条目（word 字段与输入完全一致）；\
            释义按常用度排序，最多 2 条；不要输出英文释义与罗马字。""";

    private final LlmClient llmClient;
    private final ObjectMapper om;
    private final com.vid2note.learn.DictLibraryService dictLibrary;

    public VocabStep(LlmClient llmClient, ObjectMapper om, com.vid2note.learn.DictLibraryService dictLibrary) {
        this.llmClient = llmClient;
        this.om = om;
        this.dictLibrary = dictLibrary;
    }

    @Override
    public String name() {
        return "vocab";
    }

    @Override
    public boolean skip(TaskContext ctx) {
        // 未配置大模型时跳过（与 SummarizeStep 一致）：词典未命中词的 LLM 兜底不可用，
        // 否则最后一步 NPE 使已转写成功的任务被判 FAILED
        return ctx.getLlm() == null || !ctx.getLlm().configured()
                || ctx.ops().hasArtifact(TaskArtifact.VOCAB) || !ctx.ops().hasArtifact(TaskArtifact.CUES);
    }

    @Override
    public void run(TaskContext ctx) throws IOException {
        ctx.checkCancelled();
        List<Cue> cues = om.readValue(Path.of(ctx.ops().artifactPath(TaskArtifact.CUES)).toFile(),
                new com.fasterxml.jackson.core.type.TypeReference<List<Cue>>() {
                });
        if (cues.isEmpty()) {
            log.info("字幕为空，跳过词汇表: taskId={}", ctx.taskId());
            return;
        }
        StringBuilder text = new StringBuilder();
        for (Cue c : cues) {
            text.append(c.t()).append(' ');
        }
        // #38 日语试点：日语走 Kuromoji 词频 + 日汉提示词，英文沿用 ECDICT+LLM 现有链路
        if ("ja".equals(SubtitleI18nService.detectLang(cues))) {
            runJa(ctx, text.toString());
            return;
        }
        if (!isEnglish(text.toString())) {
            log.info("非英文字幕，跳过词汇表: taskId={}", ctx.taskId());
            return;
        }
        ctx.ops().status(TaskStatus.SUMMARIZING, 94, "生成视频词汇表…");

        TaskContext.LlmConfig llm = ctx.getLlm();
        List<Map.Entry<String, Integer>> freq = wordFreq(text.toString());
        if (freq.size() < MIN_DISTINCT_WORDS) {
            log.info("独立词过少({})，跳过词汇表: taskId={}", freq.size(), ctx.taskId());
            return;
        }

        // 词头释义：优先词典库（批量查、单连接，秒级），未命中的词才交给 LLM 分批补齐——大幅提速
        Map<String, Map<String, Object>> byWord = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        Map<String, DictVO> dictHitsMap = dictLibrary.lookupBatch(ctx.getTask().getUserId(),
                freq.stream().map(Map.Entry::getKey).toList());
        for (Map.Entry<String, Integer> e : freq) {
            ctx.checkCancelled();
            DictVO vo = dictHitsMap.get(e.getKey().toLowerCase(Locale.ROOT));
            if (vo != null && !vo.senses().isEmpty()) {
                List<Map<String, Object>> senses = new ArrayList<>();
                for (DictVO.Sense sn : vo.senses()) {
                    if (!sn.def().isBlank() && senses.size() < 2) {
                        senses.add(Map.of("pos", sn.pos() == null ? "" : sn.pos(), "def", sn.def()));
                    }
                }
                if (!senses.isEmpty()) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("word", e.getKey());
                    entry.put("lemma", vo.lemma() == null ? "" : vo.lemma());
                    entry.put("uk", vo.uk() == null ? "" : vo.uk());
                    entry.put("us", vo.us() == null ? "" : vo.us());
                    entry.put("senses", senses);
                    entry.put("count", e.getValue());
                    // 释义来源落进词条（#12② 收藏到生词本时透传）：词典命中=词典名
                    entry.put("source", vo.source() == null ? "" : vo.source());
                    byWord.put(e.getKey(), entry);
                    continue;
                }
            }
            missing.add(e.getKey());
        }
        int dictHits = freq.size() - missing.size();
        log.info("词汇表词典命中 {}/{}，其余 {} 词走大模型: taskId={}", dictHits, freq.size(), missing.size(), ctx.taskId());

        // LLM 补齐缺失词（分批；按词头聚合，模型偶发重复时保留首批）
        for (int i = 0; i < missing.size(); i += BATCH_SIZE) {
            ctx.checkCancelled();
            List<String> batch = missing.subList(i, Math.min(i + BATCH_SIZE, missing.size()));
            StringBuilder wordsLine = new StringBuilder();
            for (String w : batch) {
                wordsLine.append(w).append('(').append(freqOf(freq, w)).append(") ");
            }
            List<LlmClient.ChatMessage> msgs = List.of(LlmClient.ChatMessage.system(SYSTEM_PROMPT),
                    LlmClient.ChatMessage.user(wordsLine.toString()));
            JsonNode arr = parseJsonArray(llmClient.chatDirect(llm.baseUrl(), llm.apiKey(), llm.model(),
                    msgs, 4000, llm.noThinking()), om);
            if (arr.size() < batch.size()) {
                // 解析条数不足：输出可能被 max_tokens 截断（JSON 缺闭合 ]），加倍上限重试一次，取解析条数多的一版
                JsonNode retryArr = parseJsonArray(llmClient.chatDirect(llm.baseUrl(), llm.apiKey(), llm.model(),
                        msgs, 8000, llm.noThinking()), om);
                if (retryArr.size() > arr.size()) {
                    arr = retryArr;
                }
            }
            for (JsonNode n : arr) {
                String word = n.path("word").asText("").trim();
                if (word.isEmpty() || byWord.containsKey(word.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                List<Map<String, Object>> senses = new ArrayList<>();
                for (JsonNode s : n.path("senses")) {
                    String def = s.path("def").asText("").trim();
                    if (!def.isEmpty() && senses.size() < 2) {
                        senses.add(Map.of("pos", s.path("pos").asText("").trim(), "def", def));
                    }
                }
                if (senses.isEmpty()) {
                    continue;
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("word", word);
                entry.put("lemma", n.path("lemma").asText("").trim());
                entry.put("uk", n.path("uk").asText("").trim());
                entry.put("us", n.path("us").asText("").trim());
                entry.put("senses", senses);
                entry.put("count", freqOf(freq, word));
                // 释义来源落进词条（#12②）：LLM 兜底=模型名
                entry.put("source", llm.model());
                byWord.put(word.toLowerCase(Locale.ROOT), entry);
            }
            int done = dictHits + Math.min(i + BATCH_SIZE, missing.size());
            ctx.ops().progress(94, "生成视频词汇表… " + done + "/" + freq.size());
        }
        if (byWord.isEmpty()) {
            log.warn("词汇表生成结果为空: taskId={}", ctx.taskId());
            return;
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lang", "en");
        out.put("words", new ArrayList<>(byWord.values()));
        Path dir = Path.of(ctx.getTask().getFileDir());
        com.vid2note.common.util.AtomicFiles.writeString(dir.resolve("vocab.json"), om.writeValueAsString(out));
        ctx.ops().addArtifact(TaskArtifact.VOCAB, dir.resolve("vocab.json").toString());
        ctx.ops().progress(96, "词汇表完成（" + byWord.size() + " 词）");
        log.info("词汇表完成: taskId={}, words={}", ctx.taskId(), byWord.size());
    }

    // ================= 日语词汇表（#38 日语试点 2026-12-15） =================

    /** 日语词频条目：base=词典形、reading=平假名读音、count=出现次数 */
    record JaWord(String base, String reading, int count) {
    }

    /**
     * 日语词汇表：Kuromoji 内容词（名词/动词/形容词/副词，排除助词/助动词/代词/数词）按词典形聚合，
     * 交 LLM 批量生成日汉词条；reading 落 uk 字段（前端按日语显示「读音」，不展示英美音标）。
     */
    private void runJa(TaskContext ctx, String text) throws IOException {
        ctx.ops().status(TaskStatus.SUMMARIZING, 94, "生成日语词汇表…");
        TaskContext.LlmConfig llm = ctx.getLlm();
        List<JaWord> freq = wordFreqJa(text);
        if (freq.size() < MIN_DISTINCT_WORDS) {
            log.info("独立词过少({})，跳过日语词汇表: taskId={}", freq.size(), ctx.taskId());
            return;
        }
        Map<String, JaWord> byBase = new LinkedHashMap<>();
        for (JaWord w : freq) {
            byBase.put(w.base(), w);
        }
        Map<String, Map<String, Object>> byWord = new LinkedHashMap<>();
        int done = 0;
        for (int i = 0; i < freq.size(); i += BATCH_SIZE) {
            ctx.checkCancelled();
            List<JaWord> batch = freq.subList(i, Math.min(i + BATCH_SIZE, freq.size()));
            StringBuilder wordsLine = new StringBuilder();
            for (JaWord w : batch) {
                wordsLine.append(w.base()).append('(').append(w.reading())
                        .append(", ").append(w.count()).append(") ");
            }
            List<LlmClient.ChatMessage> msgs = List.of(LlmClient.ChatMessage.system(SYSTEM_PROMPT_JA),
                    LlmClient.ChatMessage.user(wordsLine.toString()));
            JsonNode arr = parseJsonArray(llmClient.chatDirect(llm.baseUrl(), llm.apiKey(), llm.model(),
                    msgs, 4000, llm.noThinking()), om);
            if (arr.size() < batch.size()) {
                JsonNode retryArr = parseJsonArray(llmClient.chatDirect(llm.baseUrl(), llm.apiKey(), llm.model(),
                        msgs, 8000, llm.noThinking()), om);
                if (retryArr.size() > arr.size()) {
                    arr = retryArr;
                }
            }
            for (JsonNode n : arr) {
                String returned = n.path("word").asText("").trim();
                JaWord w = byBase.get(returned);
                if (w == null && !returned.isEmpty()) {
                    w = byBase.get(JaText.baseOf(returned));
                }
                if (w == null || byWord.containsKey(w.base())) {
                    continue;
                }
                List<Map<String, Object>> senses = new ArrayList<>();
                for (JsonNode s : n.path("senses")) {
                    String def = s.path("def").asText("").trim();
                    if (!def.isEmpty() && senses.size() < 2) {
                        senses.add(Map.of("pos", s.path("pos").asText("").trim(), "def", def));
                    }
                }
                if (senses.isEmpty()) {
                    continue;
                }
                String reading = JaText.toHiragana(n.path("reading").asText("").trim());
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("word", w.base());
                entry.put("lemma", w.base());
                entry.put("uk", reading.isEmpty() ? w.reading() : reading);
                entry.put("us", "");
                entry.put("senses", senses);
                entry.put("count", w.count());
                entry.put("source", llm.model());
                byWord.put(w.base(), entry);
            }
            done += batch.size();
            ctx.ops().progress(94, "生成日语词汇表… " + Math.min(done, freq.size()) + "/" + freq.size());
        }
        if (byWord.isEmpty()) {
            log.warn("日语词汇表生成结果为空: taskId={}", ctx.taskId());
            return;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lang", "ja");
        out.put("words", new ArrayList<>(byWord.values()));
        Path dir = Path.of(ctx.getTask().getFileDir());
        com.vid2note.common.util.AtomicFiles.writeString(dir.resolve("vocab.json"), om.writeValueAsString(out));
        ctx.ops().addArtifact(TaskArtifact.VOCAB, dir.resolve("vocab.json").toString());
        ctx.ops().progress(96, "词汇表完成（" + byWord.size() + " 词）");
        log.info("日语词汇表完成: taskId={}, words={}", ctx.taskId(), byWord.size());
    }

    /** 日语词频：Kuromoji 内容词按词典形聚合（读音取首个非空），按出现次数降序、同频按词典形排序 */
    static List<JaWord> wordFreqJa(String text) {
        Map<String, JaWord> map = new LinkedHashMap<>();
        for (JaText.Token t : JaText.tokenize(text)) {
            if (!t.content()) {
                continue;
            }
            String base = t.base().trim();
            if (base.isEmpty() || base.matches("[0-9０-９]+")) {
                continue;
            }
            String reading = JaText.toHiragana(t.reading()).trim();
            map.merge(base, new JaWord(base, reading, 1), (a, b) -> new JaWord(
                    a.base(), a.reading().isEmpty() ? b.reading() : a.reading(), a.count() + b.count()));
        }
        List<JaWord> sorted = new ArrayList<>(map.values());
        sorted.sort((a, b) -> {
            int c = Integer.compare(b.count(), a.count());
            return c != 0 ? c : a.base().compareTo(b.base());
        });
        return sorted.subList(0, Math.min(MAX_WORDS, sorted.size()));
    }

    /** 英文判定：取前 5000 字符，ASCII 字母占非空白字符比例超阈值 */
    private static boolean isEnglish(String text) {
        String s = text.length() > 5000 ? text.substring(0, 5000) : text;
        long letters = 0;
        long total = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                continue;
            }
            total++;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                letters++;
            }
        }
        return total > 0 && (double) letters / total >= EN_RATIO;
    }

    /** 词频统计：小写化、取 [a-zA-Z']+、长度≥2，按出现次数降序（同频字母序），截前 MAX_WORDS */
    private static List<Map.Entry<String, Integer>> wordFreq(String text) {
        Map<String, Integer> freq = new HashMap<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[a-zA-Z']+").matcher(text);
        while (m.find()) {
            String w = m.group().toLowerCase(Locale.ROOT).replaceAll("^'+|'+$", "");
            if (w.length() >= 2 && w.matches(".*[a-z].*")) {
                freq.merge(w, 1, Integer::sum);
            }
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(freq.entrySet());
        sorted.sort((a, b) -> {
            int c = Integer.compare(b.getValue(), a.getValue());
            return c != 0 ? c : a.getKey().compareTo(b.getKey());
        });
        return sorted.subList(0, Math.min(MAX_WORDS, sorted.size()));
    }

    private static int freqOf(List<Map.Entry<String, Integer>> freq, String word) {
        String w = word.toLowerCase(Locale.ROOT);
        return freq.stream().filter(e -> e.getKey().equals(w)).findFirst().map(Map.Entry::getValue).orElse(0);
    }

    /** 模型输出容错：剥围栏，取首个 [ 到最后一个 ] 之间的 JSON 数组；解析失败返回空数组 */
    private static JsonNode parseJsonArray(String content, ObjectMapper om) {
        String json = content == null ? "" : content.trim();
        int l = json.indexOf('[');
        int r = json.lastIndexOf(']');
        if (l < 0 || r <= l) {
            return om.createArrayNode();
        }
        try {
            return om.readTree(json.substring(l, r + 1));
        } catch (Exception e) { log.debug("解析词汇结果失败，按空数组处理: {}", e.getClass().getSimpleName());
            return om.createArrayNode();
        }
    }
}
