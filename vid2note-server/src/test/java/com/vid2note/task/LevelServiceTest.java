package com.vid2note.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.learn.DictLibraryService.RankRow;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 难度定级算法（docs/07 §1/§11）：语言门控 / 样本量 / 覆盖率基准级 / 语速句长修正 / OOV 剔除 / band 映射 / MATTR */
class LevelServiceTest {

    private static final ObjectMapper OM = new ObjectMapper();

    /** 桩词典：word → RankRow（bnc/frq/tag），键小写 */
    private static Function<List<String>, Map<String, RankRow>> dict(Map<String, RankRow> table) {
        return words -> {
            Map<String, RankRow> out = new LinkedHashMap<>();
            for (String w : words) {
                RankRow r = table.get(w.toLowerCase());
                if (r != null) {
                    out.put(w.toLowerCase(), r);
                }
            }
            return out;
        };
    }

    /** 桩 CEFR-J：word → 等级串，键小写 */
    private static Function<List<String>, Map<String, String>> cefr(Map<String, String> table) {
        return words -> {
            Map<String, String> out = new LinkedHashMap<>();
            for (String w : words) {
                String lv = table.get(w.toLowerCase());
                if (lv != null) {
                    out.put(w.toLowerCase(), lv);
                }
            }
            return out;
        };
    }

    private static RankRow bnc(int rank) {
        return new RankRow("x", null, rank, null, null);
    }

    /**
     * 词序列 → 中性时长 cue 列表：每 4 词一句、句末加句号（mergeSentences 按句末标点收句——
     * cue 是短语碎片，无标点会被并成一句，句长修正就不再中性），每句 perCueSec 秒。
     * 40 词 10 句 @1.6s → wpm=150（无修正）、句长=4（无修正），双修正中性。
     */
    private static List<Cue> neutralCues(List<String> words, double perCueSec) {
        List<Cue> out = new ArrayList<>();
        for (int i = 0; i < words.size(); i += 4) {
            StringBuilder sb = new StringBuilder();
            for (int j = i; j < Math.min(i + 4, words.size()); j++) {
                sb.append(words.get(j)).append(' ');
            }
            out.add(new Cue(out.size() * perCueSec, out.size() * perCueSec + perCueSec, sb.toString().trim() + "."));
        }
        return out;
    }

    private static List<String> rep(List<String> words, int times) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < times; i++) {
            out.addAll(words);
        }
        return out;
    }

    private static LevelService.LevelOutcome compute(List<Cue> cues, String lang, Map<String, RankRow> dict) {
        return compute(cues, lang, dict, Map.of());
    }

    private static LevelService.LevelOutcome compute(List<Cue> cues, String lang, Map<String, RankRow> dict,
                                                     Map<String, String> cefrTable) {
        return LevelService.compute(cues, lang, Map.of(), dict(dict), cefr(cefrTable), OM);
    }

    private static LevelService.LevelOutcome compute(List<Cue> cues, String lang, Map<String, RankRow> dict,
                                                     Map<String, String> cefrTable, Map<String, String> vocabLemmas) {
        return LevelService.compute(cues, lang, vocabLemmas, dict(dict), cefr(cefrTable), OM);
    }

    private static Map<String, RankRow> commonDict(int rank) {
        Map<String, RankRow> dict = new HashMap<>();
        for (String w : List.of("the", "cat", "is", "on", "mat", "and", "dog", "bed", "near",
                "sat", "down", "was", "ran", "out", "to", "too", "very", "so", "like")) {
            dict.put(w, bnc(rank));
        }
        return dict;
    }

    @Test
    void 简单文本A1() {
        // 40 个有效 token 全部 bnc≤1000 → cov(A1)=100% → A1
        List<Cue> cues = neutralCues(rep(List.of("the", "cat", "is", "on", "the", "mat", "and", "the", "dog", "is"), 4), 1.6);
        LevelService.LevelOutcome r = compute(cues, "en", commonDict(500));
        assertEquals("A1", r.level());
        assertNotNull(r.metrics());
        assertTrue(r.metrics().contains("\"tokens\":40"));
        assertTrue(r.metrics().contains("\"a1\":40"));
        assertTrue(r.metrics().contains("\"level\":\"A1\""));
    }

    @Test
    void 难文本C2() {
        // 40 个 token 全部 rank>8000 → cov(A1..C1) 全不过 → C2
        List<Cue> cues = neutralCues(rep(List.of("quixotic", "perspicacious", "obfuscate", "serendipitous", "ephemeral"), 8), 1.6);
        Map<String, RankRow> dict = new HashMap<>();
        for (String w : List.of("quixotic", "perspicacious", "obfuscate", "serendipitous", "ephemeral")) {
            dict.put(w, bnc(12000));
        }
        LevelService.LevelOutcome r = compute(cues, "en", dict);
        assertEquals("C2", r.level());
        assertTrue(r.metrics().contains("\"c2\":40"));
    }

    @Test
    void 覆盖率取档到C1() {
        // 33 个常用词（bnc 500）+ 7 个 rank 7000（C1 带，共 40 token）：cov(A1)=82.5%<85%，cov(C1)=100% → C1
        //（85% 阈值为 2026-11-16 真数据校准值，见 LevelService.COVER_THRESHOLD 注释）
        List<String> words = rep(List.of("the", "cat", "is", "on", "the", "mat", "and", "the", "dog", "is"), 3);
        words.addAll(List.of("nuanced", "juxtapose", "paradigm", "allegory", "heuristic",
                "pragmatic", "eloquent"));
        Map<String, RankRow> dict = commonDict(500);
        for (String w : List.of("nuanced", "juxtapose", "paradigm", "allegory", "heuristic",
                "pragmatic", "eloquent")) {
            dict.put(w, bnc(7000));
        }
        LevelService.LevelOutcome r = compute(neutralCues(words, 1.6), "en", dict);
        assertEquals("C1", r.level());
    }

    @Test
    void 查不到词典的词OOV剔除不计入分母() {
        // 40 token 中 2 个中段大写专名（词典查不到）→ OOV 剔除不计入分子分母（#24③，旧版保守计 C2）：
        // eff=38 全部 A1 带，c2=0，oov=2
        List<Cue> cues = neutralCues(List.of(
                "the", "cat", "is", "on",
                "the", "mat", "ZebraCorp", "and",
                "the", "dog", "is", "on",
                "the", "bed", "is", "near",
                "the", "cat", "sat", "down",
                "and", "the", "mat", "was",
                "the", "dog", "ran", "out",
                "to", "the", "bed", "and",
                "the", "cat", "is", "on",
                "the", "mat", "ZebraCorp", "too"), 1.6);
        LevelService.LevelOutcome r = compute(cues, "en", commonDict(500));
        assertEquals("A1", r.level());
        assertTrue(r.metrics().contains("\"tokens\":38"));
        assertTrue(r.metrics().contains("\"oov\":2"));
        assertTrue(r.metrics().contains("\"c2\":0"));
    }

    @Test
    void 句首大写普通词照常计入() {
        // "The" 部分出现在 cue 句首、部分出现在句中——只要词典命中就计入（OOV 剔除只作用于查不到的词）
        List<Cue> cues = neutralCues(rep(List.of("The", "cat", "is", "on", "the", "mat"), 7), 1.6);
        LevelService.LevelOutcome r = compute(cues, "en", commonDict(500));
        assertEquals("A1", r.level());
        assertTrue(r.metrics().contains("\"tokens\":42"));
    }

    @Test
    void 句首大写查不到词典同OOV剔除() {
        // 句首大写 + 词典查不到（句首真专名，Lewis/Krishnamurti 类）→ 与句中专名同口径 OOV 剔除（#24④）
        List<Cue> cues = neutralCues(List.of(
                "Quixotic", "cat", "is", "on",
                "the", "mat", "is", "on",
                "the", "cat", "is", "on",
                "the", "mat", "is", "on",
                "the", "cat", "is", "on",
                "the", "mat", "is", "on",
                "the", "cat", "is", "on",
                "the", "mat", "is", "on",
                "the", "cat", "is", "on",
                "the", "mat", "is", "on"), 1.6);
        LevelService.LevelOutcome r = compute(cues, "en", commonDict(500));
        // 句首 Quixotic OOV 剔除（eff=39，oov=1），其余 39 个 A1
        assertEquals("A1", r.level());
        assertTrue(r.metrics().contains("\"tokens\":39"));
        assertTrue(r.metrics().contains("\"oov\":1"));
        assertTrue(r.metrics().contains("\"c2\":0"));
    }

    @Test
    void exchange原形跟进() {
        // "leads" 行存在但 bnc/frq 全空（ECDICT 屈折形常态）+ exchange 0:lead → 跟进原形行 rank 1200 → A2
        List<String> words = rep(List.of("they", "keep", "leads", "with", "them", "there"), 7);
        Map<String, RankRow> dict = new HashMap<>();
        for (String w : List.of("they", "keep", "with", "them", "there")) {
            dict.put(w, bnc(500));
        }
        dict.put("leads", new RankRow("leads", "0:lead", null, null, null));
        dict.put("lead", bnc(1200));
        LevelService.LevelOutcome r = compute(neutralCues(words, 1.6), "en", dict);
        assertTrue(r.metrics().contains("\"c2\":0"));
        assertTrue(r.metrics().contains("\"a1\":" + (42 - 7)));
        assertTrue(r.metrics().contains("\"a2\":7"));
    }

    @Test
    void 无信息行同OOV剔除() {
        // 行存在但无 rank/tags（America 类专名行）：大写/小写一律 OOV 剔除不计入分母（旧版小写保守计 C2）
        List<String> words = List.of(
                "the", "cat", "Americorp", "on",
                "the", "mat", "is", "on",
                "the", "cat", "is", "on",
                "the", "mat", "is", "on",
                "the", "cat", "americorp", "on",
                "the", "mat", "is", "on",
                "the", "cat", "is", "on",
                "the", "mat", "is", "on",
                "the", "cat", "is", "on",
                "the", "mat", "is", "on");
        Map<String, RankRow> dict = new HashMap<>();
        for (String w : List.of("the", "cat", "on", "mat", "is")) {
            dict.put(w, bnc(500));
        }
        dict.put("Americorp", new RankRow("Americorp", null, null, null, null));
        dict.put("americorp", new RankRow("americorp", null, null, null, null));
        LevelService.LevelOutcome r = compute(neutralCues(words, 1.6), "en", dict);
        assertTrue(r.metrics().contains("\"tokens\":38"));
        assertTrue(r.metrics().contains("\"oov\":2"));
        assertTrue(r.metrics().contains("\"c2\":0"));
    }

    @Test
    void cefrJ优先于rank() {
        // #25：CEFR-J 直查优先——energy 在 ECDICT rank≈900（A1 带）但 CEFR-J=B2（语料频率≠习得难度）→ 取 B2
        List<Cue> cues = neutralCues(rep(List.of("the", "energy", "is", "real", "and", "the", "cat", "runs"), 5), 1.6);
        Map<String, RankRow> dict = commonDict(500);
        dict.put("energy", bnc(900));
        dict.put("real", bnc(500));
        dict.put("runs", bnc(500));
        LevelService.LevelOutcome r = compute(cues, "en", dict, Map.of("energy", "B2"));
        // energy×5 落 b2 带，其余 35 落 a1 → cov(A1)=87.5%≥85% → 基准 A1（修正中性）
        assertEquals("A1", r.level());
        assertTrue(r.metrics().contains("\"b2\":5"));
        assertTrue(r.metrics().contains("\"a1\":35"));
    }

    @Test
    void cefrJ词头还原跟进() {
        // "leads" 无 ECDICT 行 → vocab lemma 还原（leads→lead）→ CEFR-J lead → C1（还原候选的 CEFR-J 兜底）
        List<String> words = rep(List.of("they", "keep", "leads", "with", "them", "there"), 7);
        Map<String, RankRow> dict = new HashMap<>();
        for (String w : List.of("they", "keep", "with", "them", "there")) {
            dict.put(w, bnc(500));
        }
        Map<String, String> cefrTable = new HashMap<>();
        cefrTable.put("lead", "C1");
        LevelService.LevelOutcome r = compute(neutralCues(words, 1.6), "en", dict, cefrTable, Map.of("leads", "lead"));
        assertTrue(r.metrics().contains("\"c1\":7"));
        assertTrue(r.metrics().contains("\"a1\":35"));
    }

    @Test
    void tags兜底与rank优先() {
        assertEquals(0, LevelService.bandOfRank(1));
        assertEquals(0, LevelService.bandOfRank(1000));
        assertEquals(1, LevelService.bandOfRank(1001));
        assertEquals(2, LevelService.bandOfRank(3500));
        assertEquals(3, LevelService.bandOfRank(3501));
        assertEquals(4, LevelService.bandOfRank(8000));
        assertEquals(5, LevelService.bandOfRank(8001));
        // tags 兜底（无 rank）：zk→A2(1)，多标签取最常用档，gre→C2(5)，无 tags→C2
        assertEquals(1, LevelService.bandOfRow(new RankRow("w", null, null, null, "zk gk")));
        assertEquals(2, LevelService.bandOfRow(new RankRow("w", null, null, null, "gk cet4")));
        assertEquals(5, LevelService.bandOfRow(new RankRow("w", null, null, null, "gre")));
        assertEquals(5, LevelService.bandOfRow(new RankRow("w", null, null, null, null)));
        // rank 优先于 tags；frq 更小者生效
        assertEquals(2, LevelService.bandOfRow(new RankRow("w", null, 3000, null, "gre")));
        assertEquals(0, LevelService.bandOfRow(new RankRow("w", null, 3000, 800, null)));
    }

    @Test
    void 短样本不打标() {
        Map<String, RankRow> dict = new HashMap<>();
        dict.put("cat", bnc(500));
        LevelService.LevelOutcome r = compute(List.of(new Cue(0, 3, "the cat is here")), "en", dict);
        assertNull(r.level());
        assertNull(r.metrics());
    }

    @Test
    void 中文任务不打标() {
        LevelService.LevelOutcome r = compute(
                List.of(new Cue(0, 3, "今天天气真好我们出去玩吧大家都很开心"), new Cue(3, 6, "第二条字幕内容也是中文的这样语言门控就会拦住")),
                "zh", Map.of());
        assertEquals("zh", r.lang());
        assertNull(r.level());
        assertNull(r.metrics());
    }

    @Test
    void 非英文lang为null不打标() {
        LevelService.LevelOutcome r = compute(List.of(new Cue(0, 3, "hello world this is fine")), null, Map.of());
        assertNull(r.level());
    }

    @Test
    void 语速过快升一档() {
        // 4 句各 10 词 / 共 10s → wpm=240≥170 且在护栏内（+1）；句长 10<20 句长修正中性 → A1+1=A2
        List<String> words = rep(List.of("the", "cat", "is", "on", "the", "mat", "and", "the", "dog", "is"), 4);
        List<Cue> cues = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            cues.add(new Cue(i * 2.5, i * 2.5 + 2.5, String.join(" ", words.subList(i * 10, i * 10 + 10)) + "."));
        }
        LevelService.LevelOutcome r = compute(cues, "en", commonDict(500));
        assertEquals("A2", r.level());
        assertTrue(r.metrics().contains("\"wpmSuspicious\":false"));
    }

    @Test
    void 语速句长双修正叠加封顶2() {
        // 单 cue 40 词 / 10s → wpm=240（+1）、句长 40≥20（+1）→ 合计 +2（ADJ_CAP）→ A1+2=B1
        String text = String.join(" ", rep(List.of("the", "cat", "is", "on", "the", "mat", "and", "the", "dog", "is"), 4));
        LevelService.LevelOutcome r = compute(List.of(new Cue(0, 10, text)), "en", commonDict(500));
        assertEquals("B1", r.level());
    }

    @Test
    void 语速过慢降一档() {
        // 每句 4 词（句长中性）+ 2.2s/句 → wpm=40/22*60≈109∈[100,120) → −1 → B1−1=A2
        //（80 wpm 版本被 #24② 范围护栏拦截，见下一用例）
        List<Cue> cues = neutralCues(rep(List.of("the", "cat", "is", "on", "the", "mat", "and", "the", "dog", "is"), 4), 2.2);
        LevelService.LevelOutcome r = compute(cues, "en", commonDict(3000));
        assertEquals("A2", r.level());
    }

    @Test
    void wpm越界护栏不参与修正() {
        // 3.0s/句 → wpm=80<100 出界 → 不修正仅标记（#24②，旧版会误触发 −1）
        List<Cue> cues = neutralCues(rep(List.of("the", "cat", "is", "on", "the", "mat", "and", "the", "dog", "is"), 4), 3.0);
        LevelService.LevelOutcome r = compute(cues, "en", commonDict(3000));
        assertEquals("B1", r.level());
        assertTrue(r.metrics().contains("\"wpmSuspicious\":true"));
    }

    @Test
    void 句长统计剔除填充词() {
        // #24⑤：40 词 10 句（每句 4 词）含 8 个填充词（so/like，词典命中计入 bands+filler）→ avgSent=3.2 而非 4；
        // fillerPct=0.2≥6% 语流修正 +1 → A1+1=A2（句长修正不再被填充词推高）
        List<Cue> cues = neutralCues(rep(List.of("the", "so", "cat", "is", "on", "the", "like", "mat", "and", "dog"), 4), 1.6);
        LevelService.LevelOutcome r = compute(cues, "en", commonDict(500));
        assertTrue(r.metrics().contains("\"avgSent\":3.2"));
        assertTrue(r.metrics().contains("\"fillerPct\":0.2"));
        assertEquals("A2", r.level());
    }

    @Test
    void cue重叠区间并集算语速() {
        // #24①：cue 端点交叠（豆包 ASR 常态）——逐条累加 2+2=4s，并集=3s；40 词/3s=800wpm（出界标可疑），
        // 40 词/4s=600wpm 同出界——直接断言并集值
        List<Cue> cues = List.of(new Cue(0, 2, "the cat is on"), new Cue(1, 3, "the mat is near"));
        assertEquals(3.0, LevelService.mergedSpeechSeconds(cues), 1e-9);
        // 相接不重叠：2+2=4（相接段中间无空隙，并集等价于累加）
        List<Cue> touching = List.of(new Cue(0, 2, "a"), new Cue(2, 4, "b"));
        assertEquals(4.0, LevelService.mergedSpeechSeconds(touching), 1e-9);
    }

    @Test
    void mattr重复文本低于多样文本() {
        // #27：MATTR 滑窗归一——重复词汇文本显著低于多样词汇文本；不足一窗退化为普通 TTR
        //（token 分词只收 [a-zA-Z']+，测试词必须纯字母）
        List<String> rich = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            rich.add("z" + (char) ('a' + i / 26) + (char) ('a' + i % 26)); // 600 个互异纯字母词
        }
        List<String> poor = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            poor.add(List.of("the", "cat", "is", "on", "mat").get(i % 5));
        }
        double mRich = LevelService.mattrOf(LevelService.tokenize(neutralCues(rich, 1.6)));
        double mPoor = LevelService.mattrOf(LevelService.tokenize(neutralCues(poor, 1.6)));
        assertTrue(mRich > 0.9);
        assertTrue(mPoor < 0.1);
        List<Cue> shortCues = neutralCues(List.of("the", "cat", "is", "on", "the", "mat", "and", "dog"), 1.6);
        assertTrue(LevelService.mattrOf(LevelService.tokenize(shortCues)) < 1.0);
    }

    @Test
    void 从句密度与句数挂钩() {
        // #27：从属词计数/句数——4 句共 3 个从属词（that/if/when）→ 0.75
        List<String> words = List.of("the", "that", "cat", "if", "the", "when", "mat", "is",
                "the", "cat", "is", "on", "the", "mat", "is", "on");
        List<Cue> cues = neutralCues(words, 1.6);
        int sentCount = LevelService.mergeSentences(cues).size();
        assertEquals(0.75, LevelService.clauseDensity(LevelService.tokenize(cues), sentCount), 1e-9);
    }
}
