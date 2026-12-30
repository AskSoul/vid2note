package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.learn.DictSqliteSupport.RankRow;
import com.vid2note.learn.JaText;
import com.vid2note.learn.JlptLexicon;
import com.vid2note.learn.SubtitleI18nService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * 素材难度分级（docs/07，需求池 #2）：对英文视频任务本地离线判定 CEFR 等级 A1~C2，不调 LLM。
 * 词带数据源（#25 2026-11-19 改序）：CEFR-J Wordlist（第一优先，直查表）→ ECDICT 词频列（bnc/frq/tags）；
 * 算法：token 覆盖率取 85% 档为基准级 + 语速/句长/语流/时长修正（合计 ±2 封顶）；
 * OOV（含词头还原后仍查不到词带）不计入分子分母、metrics.oov 单独报告（#24③④）；
 * speechSec 按 cue 区间并集合并（#24①，豆包 ASR 相邻 cue 端点大面积交叠）。
 * 产物落 video_task.lang / lang_level / level_metrics 三列（本次会话内迁移见 SchemaMigration）。
 */
@Service
public class LevelService {

    private static final Logger log = LoggerFactory.getLogger(LevelService.class);

    /** 等级序（band index 0..5 ↔ A1..C2） */
    static final String[] LEVELS = {"A1", "A2", "B1", "B2", "C1", "C2"};
    static final String[] BAND_KEYS = {"a1", "a2", "b1", "b2", "c1", "c2"};

    /** rank 分档点：≤1000 A1、≤2000 A2、≤3500 B1、≤5000 B2、≤8000 C1，其余 C2（docs/07 §1.4，全部常量化便于调参） */
    private static final int[] RANK_BANDS = {1000, 2000, 3500, 5000, 8000};

    /** tags 兜底（无 rank 时）：zk→A2；gk/cet4→B1；cet6/ky→B2；toefl/ielts→C1；gre→C2（取最常用档） */
    private static final Map<String, Integer> TAG_BAND = Map.ofEntries(
            Map.entry("zk", 1), Map.entry("gk", 2), Map.entry("cet4", 2),
            Map.entry("cet6", 3), Map.entry("ky", 3),
            Map.entry("toefl", 4), Map.entry("ielts", 4), Map.entry("gre", 5));

    /** 有效 token 总数下限：不足视为样本太短，不打标（docs/07 §1.5） */
    private static final int MIN_TOKENS = 30;
    /**
     * 基准级覆盖率阈值：累计覆盖率 cov(k) 第一个 ≥85% 的档。
     * 2026-11-16 真数据校准（docs/07 §5，方案原定 95%）：自然文本 band 级覆盖率受 Zipf 长尾压制
     * （大众内容 cov(A1)≈75-81%、cov(B1)≈85-90%，95% 结构性全落 C1/C2），85% 实测定级分布合理
     * （简单→A1/A2、大众→B1、快语速→C1）。metrics.bands 已落库，调此值只需重映射不必重算分词。
     * #25（2026-11-19）接 CEFR-J 后词带更严+OOV 剔除改变分母，阈值按全库分布重校准（见 docs/07 §11）。
     */
    private static final double COVER_THRESHOLD = 0.85;
    /** 语速修正阈值：≥170 词/分 +1，<120 −1（docs/07 §1.5） */
    private static final double WPM_FAST = 170;
    private static final double WPM_SLOW = 120;
    /** wpm 范围护栏（#24② 2026-11-19）：wpm ∉ [100,350] 视为数据可疑（cue 交叠/时长脏数据），
     *  不参与修正、metrics.wpmSuspicious 标记，防脏数据误触发 ±1；先修 speechSec 重叠 bug 再上闸 */
    private static final double WPM_GUARD_LOW = 100;
    private static final double WPM_GUARD_HIGH = 350;
    /**
     * 平均句长修正阈值（#16A 2026-11-17 按句口径修复）：有效词/句数 ≥20 → +1。
     * 旧版按 ASR cue 算（cue 是短语碎片非句子），SENT_LONG=22 对 cue 文本永不触发——先按句末标点/brk/说话人变化
     * 合并成句再算（988409 实测 cue 口径 6.1 → 按句 16.1）。
     * #24⑤（2026-11-19）：句长统计剔除填充词（与 fillerPct 同特征双重计数；988468 恰卡阈值边缘 20.5→20.2 翻转）。
     */
    private static final double SENT_LONG = 20;
    /** 语流密度修正（#16A）：填充词/话语标记占有效词比例 ≥6% → +1（so/like/right/uh/um 口径同 AI 四维分析） */
    private static final double FILLER_RATIO = 0.06;
    private static final java.util.Set<String> FILLERS = java.util.Set.of(
            "so", "like", "right", "uh", "um", "uhh", "umm", "hmm", "er", "ah");
    /**
     * #26 时长拆标（2026-11-20 用户拍板）：等级只算纯语言难度——CEFR 是国际标准语言能力量表，
     * 不含「视频长=难」维度（外部评审口径），时长不再参与等级加减；选时长需求由前端时长筛选器承接。
     * metrics.durationMin 保留落库观察。历史口径：#16A（2026-11-17）曾 ≥90min+1/≥180min 再+1
     * （选材综合难度语义，988409 B1→B2 当时验收过）。
     */
    /** 修正合计封顶（#16A 放宽）：±1 → ±2，多维修正可叠加 */
    private static final int ADJ_CAP = 2;
    /** MATTR 滑窗（#27 2026-11-19）：500 词长度归一 TTR，跨素材可比（裸 TTR 强依赖文本长度） */
    private static final int MATTR_WINDOW = 500;
    /** 从属词表（#27 从句密度启发式）：相对/补语从句与状语从句引导词，零 NLP 依赖；落库观察不进等级 */
    private static final java.util.Set<String> SUBORDINATORS = java.util.Set.of(
            "that", "which", "who", "whom", "whose", "because", "since", "although", "though",
            "while", "when", "where", "whenever", "wherever", "until", "unless", "whether",
            "if", "as", "after", "before", "once", "whereas");

    // ================= 日语判级（#38 日语试点 2026-12-15） =================
    /** JLPT 等级序（band index 0..4 ↔ N5..N1，N5 最易）；与英文 CEFR 的「band 越大越难」同向 */
    static final String[] JLPT_LEVELS = {"N5", "N4", "N3", "N2", "N1"};
    static final String[] JLPT_BAND_KEYS = {"n5", "n4", "n3", "n2", "n1"};
    /**
     * 日语语速阈值：单位=内容词（形态素）/分，不能沿用英文 word/min 阈值——日语无空格、
     * 口语约 4~6 形态素/秒。按学习者素材取 <180 慢、≥330 快（新闻朗读约 300~360）。
     * 护栏 60~600 排除 cue 时长脏数据。
     */
    private static final double JA_WPM_SLOW = 180;
    private static final double JA_WPM_FAST = 330;
    private static final double JA_WPM_GUARD_LOW = 60;
    private static final double JA_WPM_GUARD_HIGH = 600;
    /** 日语句长阈值：内容词/句 ≥30 → +1（日语形态素密度高于英文单词） */
    private static final double JA_SENT_LONG = 30;
    /** 日语填充词/话语标记（只影响修正项与 metrics，不参与词带覆盖） */
    private static final java.util.Set<String> JA_FILLERS = java.util.Set.of(
            "えー", "えーと", "えっと", "あー", "あの", "その", "まあ", "なんか", "こう", "うーん", "ちょっと");

    private final VideoTaskMapper taskMapper;
    private final TaskArtifactMapper artifactMapper;
    private final com.vid2note.learn.DictLibraryService dictLibrary;
    private final JlptLexicon jlptLexicon;
    private final ObjectMapper om;

    public LevelService(VideoTaskMapper taskMapper, TaskArtifactMapper artifactMapper,
                        com.vid2note.learn.DictLibraryService dictLibrary, JlptLexicon jlptLexicon,
                        ObjectMapper om) {
        this.taskMapper = taskMapper;
        this.artifactMapper = artifactMapper;
        this.dictLibrary = dictLibrary;
        this.jlptLexicon = jlptLexicon;
        this.om = om;
    }

    /** 定级结果：level=null 表示不打标（非英文/样本不足/数据未就绪） */
    public record LevelOutcome(String lang, String level, String metrics) {
    }

    // ================= 入口 =================

    /**
     * 单任务定级（幂等可重复跑）：读 cues+vocab → 纯本地计算 → 写 lang/lang_level/level_metrics 三列。
     * allowBackfill=true（流水线/admin 回填）时词频数据未就绪会阻塞执行一次性回填（分钟级）；
     * false（note 懒算兜底）时未就绪直接跳过，不让用户请求挂分钟级下载。
     *
     * @return 定级结果；任务不存在/已删除/无文稿返回 null
     */
    public LevelOutcome computeForTask(long taskId, boolean allowBackfill) throws IOException {
        VideoTask task = taskMapper.selectById(taskId);
        if (task == null || TaskStatus.DELETED.equals(task.getStatus())) {
            return null;
        }
        String cuesPath = artifactPath(taskId, TaskArtifact.CUES);
        if (cuesPath == null || !Files.exists(Path.of(cuesPath))) {
            return null; // 无文稿：定级不适用（LevelStep skip 同口径）
        }
        List<Cue> cues = om.readValue(Path.of(cuesPath).toFile(), new TypeReference<List<Cue>>() {
        });
        String lang = SubtitleI18nService.detectLang(cues);
        LevelOutcome outcome = new LevelOutcome(lang, null, null);
        if ("en".equals(lang)) {
            if (dictLibrary.ensureFreqData(allowBackfill)) {
                // #25 CEFR-J 批查启用（2026-11-19）：表未就绪时 cefrBatch 返回空 map，定级退化为纯 ECDICT 链（不阻塞）
                outcome = compute(cues, lang, readVocabLemmas(taskId), dictLibrary::rankTagsBatch,
                        dictLibrary::cefrBatch, om);
            } else {
                log.warn("词频数据未就绪，定级跳过: taskId={}", taskId);
            }
        } else if ("ja".equals(lang)) {
            // #38 日语试点：JLPT 词表覆盖率 + 日语语速/句长修正（离线，不依赖 ECDICT/CEFR-J）
            outcome = computeJa(cues, lang, jlptLexicon, om);
        }
        // 三列显式写（NULL 也写）：文稿重新生成后语言可能翻转（zh↔en），旧值必须清掉
        taskMapper.update(null, new LambdaUpdateWrapper<VideoTask>()
                .eq(VideoTask::getId, taskId)
                .set(VideoTask::getLang, outcome.lang())
                .set(VideoTask::getLangLevel, outcome.level())
                .set(VideoTask::getLevelMetrics, outcome.metrics()));
        return outcome;
    }

    /** 存量回填（admin 端点 /api/admin/tasks/level-recalc）：遍历有文稿且未删除的任务逐个定级 */
    public Map<String, Object> recalcAll() {
        List<Long> withCues = artifactMapper.selectList(new LambdaQueryWrapper<TaskArtifact>()
                        .eq(TaskArtifact::getType, TaskArtifact.CUES))
                .stream().map(TaskArtifact::getTaskId).distinct().toList();
        List<Long> taskIds = withCues.isEmpty() ? List.of() : taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                        .in(VideoTask::getId, withCues)
                        .ne(VideoTask::getStatus, TaskStatus.DELETED))
                .stream().map(VideoTask::getId).toList();
        int levelled = 0;
        int nonEn = 0;
        int failed = 0;
        long t0 = System.currentTimeMillis();
        for (long id : taskIds) {
            try {
                LevelOutcome r = computeForTask(id, true);
                if (r != null && r.level() != null) {
                    levelled++;
                } else {
                    nonEn++;
                }
            } catch (Exception e) {
                failed++;
                log.warn("难度回填失败: taskId={} -> {}", id, e.getMessage());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", taskIds.size());
        out.put("levelled", levelled);
        out.put("nonEn", nonEn);
        out.put("failed", failed);
        out.put("elapsedMs", System.currentTimeMillis() - t0);
        return out;
    }

    // ================= 纯计算（单测直连，不触库） =================

    /** cue 内 token：lower=小写词头、original=原样（大小写判定用） */
    record Tok(String lower, String original) {
    }

    /**
     * 定级纯计算：语言门控 → 分词（VocabStep.wordFreq 同口径）→ 词带映射（CEFR-J → ECDICT rank → tags → OOV 剔除）
     * → 覆盖率基准级 → 语速/句长修正。batchLookup=批量 ECDICT 查询（生产传 DictLibraryService::rankTagsBatch）；
     * cefrLookup=批量 CEFR-J 查询（#25，生产传 DictLibraryService::cefrBatch）；level=null=不打标。
     */
    static LevelOutcome compute(List<Cue> cues, String lang, Map<String, String> vocabLemmas,
                                Function<List<String>, Map<String, RankRow>> batchLookup,
                                Function<List<String>, Map<String, String>> cefrLookup, ObjectMapper om) {
        if (!"en".equals(lang) || cues.isEmpty()) {
            return new LevelOutcome(lang, null, null);
        }
        List<Tok> toks = tokenize(cues);
        LinkedHashSet<String> distinct = new LinkedHashSet<>();
        for (Tok t : toks) {
            distinct.add(t.lower());
        }
        // 词头还原优先级（docs/07 §1.3）：① vocab.json lemma ② 词典 exchange 0: ③ 屈折/缩写候选（两个批查
        // 内部完成，rank 侧优先取有频率信息的行——ECDICT 屈折形行 has/it's 常存在但 bnc/frq 全空）④ 原形直查。
        // 二轮批查 = row 缺失词的 vocab lemma + row 命中但无 rank 词的 exchange 原形（has→0:have）
        Map<String, RankRow> hits = batchLookup.apply(new ArrayList<>(distinct));
        Map<String, String> cefrHits = cefrLookup.apply(new ArrayList<>(distinct));
        LinkedHashSet<String> lemmaCandidates = new LinkedHashSet<>();
        for (String w : distinct) {
            RankRow row = hits.get(w);
            if (row == null) {
                String lm = vocabLemmas.get(w);
                if (lm != null && !lm.isBlank()) {
                    lemmaCandidates.add(lm.toLowerCase(Locale.ROOT));
                }
            } else if (minRank(row) == null) {
                String ex = exchangeLemma(row.exchange());
                if (ex != null) {
                    lemmaCandidates.add(ex);
                }
            }
        }
        Map<String, RankRow> lemmaHits = lemmaCandidates.isEmpty()
                ? Map.of() : batchLookup.apply(new ArrayList<>(lemmaCandidates));
        Map<String, String> lemmaCefr = lemmaCandidates.isEmpty()
                ? Map.of() : cefrLookup.apply(new ArrayList<>(lemmaCandidates));

        int[] bands = new int[6];
        int eff = 0;
        int oov = 0;
        int filler = 0;
        for (Tok t : toks) {
            // ① CEFR-J 直查（#25 第一优先）：词形命中即用，不再看 ECDICT rank（频率≠习得难度，CEFR-J 更贴听感）
            Integer band = cefrBand(cefrHits.get(t.lower()));
            RankRow row = hits.get(t.lower());
            Integer rank = row == null ? null : minRank(row);
            String tags = row == null ? null : row.tag();
            RankRow base = null;
            if (row == null) {
                String lm = vocabLemmas.get(t.lower());
                if (lm != null) {
                    String key = lm.toLowerCase(Locale.ROOT);
                    base = lemmaHits.get(key);
                    if (band == null) {
                        band = cefrBand(lemmaCefr.get(key));
                    }
                }
            }
            if (rank == null) {
                if (base == null && row != null) {
                    String ex = exchangeLemma(row.exchange());
                    if (ex != null) {
                        base = lemmaHits.get(ex);
                        if (band == null) {
                            band = cefrBand(lemmaCefr.get(ex));
                        }
                    }
                }
                if (base != null) {
                    Integer r = minRank(base);
                    if (r != null) {
                        rank = r;
                        tags = base.tag();
                    } else if (tags == null) {
                        tags = base.tag();
                    }
                }
            }
            // ② ECDICT rank / tags 兜底
            if (band == null && rank != null) {
                band = bandOfRank(rank);
            }
            if (band == null && !tagsBlank(tags)) {
                band = tagsBand(tags);
            }
            if (band == null) {
                // ③ OOV 剔除（#24③④ 2026-11-19）：含词头还原后仍无任何词带信息的词（行缺失/行无频率无标签）
                // 不再保守计 C2，也不计入分子分母——人名/新词/ASR 噪声给 C2 注水根治；句首真专名同口径
                // （原启发式只豁免「非句首大写」，句首专名仍被误计 C2，外部评审把机制理解反、真缺口在此）。
                oov++;
                continue;
            }
            bands[band]++;
            // 填充词只在计入有效词的 token 里统计（#24⑤：avgSent 与 fillerPct 口径一致）
            if (FILLERS.contains(t.lower())) {
                filler++;
            }
            eff++;
        }
        if (eff < MIN_TOKENS) {
            return new LevelOutcome(lang, null, null);
        }

        // 基准级：累计覆盖率 cov(k)=band≤k 占比，依 A1→C1 取第一个 ≥阈值 的档；全不过 → C2
        int base = 5;
        int cum = 0;
        for (int k = 0; k <= 4; k++) {
            cum += bands[k];
            if (cum >= eff * COVER_THRESHOLD) {
                base = k;
                break;
            }
        }

        // 修正项：语速 = 有效词/语音秒数（#24① speechSec=cue 区间并集）；平均句长 = 剔填充词有效词/按句合并后的句数
        // （#24⑤）；语流密度 = 填充词占比；时长不参与等级（#26 拆标，纯语言难度口径，durationMin 仅落库观察）
        double speechSec = mergedSpeechSeconds(cues);
        double wpm = speechSec >= 1 ? eff / speechSec * 60 : 0;
        boolean wpmSuspicious = wpm > 0 && (wpm < WPM_GUARD_LOW || wpm > WPM_GUARD_HIGH);
        int sentCount = mergeSentences(cues).size();
        double avgSent = sentCount > 0 ? (double) (eff - filler) / sentCount : 0;
        double fillerPct = eff > 0 ? (double) filler / eff : 0;
        double durMin = speechSec / 60.0;
        int wpmAdj = 0;
        if (wpm > 0 && !wpmSuspicious) {
            wpmAdj = wpm >= WPM_FAST ? 1 : (wpm < WPM_SLOW ? -1 : 0);
        }
        int adj = wpmAdj
                + (avgSent >= SENT_LONG ? 1 : 0)
                + (fillerPct >= FILLER_RATIO ? 1 : 0);
        adj = Math.max(-ADJ_CAP, Math.min(ADJ_CAP, adj));
        String level = LEVELS[Math.max(0, Math.min(5, base + adj))];

        Map<String, Object> bandsMap = new LinkedHashMap<>();
        for (int i = 0; i < 6; i++) {
            bandsMap.put(BAND_KEYS[i], bands[i]);
        }
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("wpm", Math.round(wpm * 10) / 10.0);
        metrics.put("wpmSuspicious", wpmSuspicious);
        metrics.put("avgSent", Math.round(avgSent * 10) / 10.0);
        metrics.put("sentCount", sentCount);
        metrics.put("fillerPct", Math.round(fillerPct * 1000) / 1000.0);
        metrics.put("durationMin", Math.round(durMin));
        metrics.put("tokens", eff);
        metrics.put("oov", oov);
        metrics.put("mattr", Math.round(mattrOf(toks) * 1000) / 1000.0);
        metrics.put("clauseDensity", Math.round(clauseDensity(toks, sentCount) * 1000) / 1000.0);
        metrics.put("bands", bandsMap);
        metrics.put("level", level);
        String metricsJson;
        try {
            metricsJson = om.writeValueAsString(metrics);
        } catch (Exception e) { log.debug("序列化等级指标失败，按空指标处理: {}", e.getClass().getSimpleName());
            metricsJson = null;
        }
        return new LevelOutcome(lang, level, metricsJson);
    }

    /**
     * 日语定级（#38 日语试点 2026-12-15）：Kuromoji 内容词 → JLPT 词表 rank（N5=1…N1=5）
     * → 累计覆盖率 85% 基准档 → 日语语速/句长/填充词修正（±2）。OOV 词（词表未收录）不计入分子分母，
     * 与英文口径一致。结果 lang_level=N5..N1（社区词表估算，非官方判定）。
     */
    static LevelOutcome computeJa(List<Cue> cues, String lang, JlptLexicon lexicon, ObjectMapper om) {
        if (!"ja".equals(lang) || cues.isEmpty()) {
            return new LevelOutcome(lang, null, null);
        }
        List<JaText.Token> toks = new ArrayList<>();
        for (Cue c : cues) {
            for (JaText.Token t : JaText.tokenize(c.t())) {
                if (t.content()) {
                    toks.add(t);
                }
            }
        }
        if (toks.size() < MIN_TOKENS) {
            return new LevelOutcome(lang, null, null);
        }
        int[] bands = new int[5];
        int eff = 0;
        int oov = 0;
        int filler = 0;
        for (JaText.Token t : toks) {
            Integer rank = lexicon.rank(t.surface(), t.base(), t.reading());
            if (rank == null) {
                oov++;
                continue;
            }
            bands[rank - 1]++;
            eff++;
            if (JA_FILLERS.contains(t.base()) || JA_FILLERS.contains(t.surface())) {
                filler++;
            }
        }
        if (eff < MIN_TOKENS) {
            return new LevelOutcome(lang, null, null);
        }
        // 基准档：累计覆盖率第一个 ≥85% 的档（N5→N1），全不过 → N1
        int base = 4;
        int cum = 0;
        for (int k = 0; k <= 3; k++) {
            cum += bands[k];
            if (cum >= eff * COVER_THRESHOLD) {
                base = k;
                break;
            }
        }
        double speechSec = mergedSpeechSeconds(cues);
        double wpm = speechSec >= 1 ? eff / speechSec * 60 : 0;
        boolean wpmSuspicious = wpm > 0 && (wpm < JA_WPM_GUARD_LOW || wpm > JA_WPM_GUARD_HIGH);
        int sentCount = mergeSentences(cues).size();
        double avgSent = sentCount > 0 ? (double) (eff - filler) / sentCount : 0;
        double fillerPct = eff > 0 ? (double) filler / eff : 0;
        double durMin = speechSec / 60.0;
        int wpmAdj = 0;
        if (wpm > 0 && !wpmSuspicious) {
            wpmAdj = wpm >= JA_WPM_FAST ? 1 : (wpm < JA_WPM_SLOW ? -1 : 0);
        }
        int adj = wpmAdj
                + (avgSent >= JA_SENT_LONG ? 1 : 0)
                + (fillerPct >= FILLER_RATIO ? 1 : 0);
        adj = Math.max(-ADJ_CAP, Math.min(ADJ_CAP, adj));
        int rankIdx = Math.max(1, Math.min(5, base + 1 + adj));
        String level = JLPT_LEVELS[rankIdx - 1];

        Map<String, Object> bandsMap = new LinkedHashMap<>();
        for (int i = 0; i < 5; i++) {
            bandsMap.put(JLPT_BAND_KEYS[i], bands[i]);
        }
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("wpm", Math.round(wpm * 10) / 10.0);
        metrics.put("wpmSuspicious", wpmSuspicious);
        metrics.put("avgSent", Math.round(avgSent * 10) / 10.0);
        metrics.put("sentCount", sentCount);
        metrics.put("fillerPct", Math.round(fillerPct * 1000) / 1000.0);
        metrics.put("durationMin", Math.round(durMin));
        metrics.put("tokens", eff);
        metrics.put("oov", oov);
        metrics.put("mattr", Math.round(mattrOfJa(toks) * 1000) / 1000.0);
        metrics.put("bands", bandsMap);
        metrics.put("level", level);
        String metricsJson;
        try {
            metricsJson = om.writeValueAsString(metrics);
        } catch (Exception e) { log.debug("序列化等级指标失败，按空指标处理: {}", e.getClass().getSimpleName());
            metricsJson = null;
        }
        return new LevelOutcome(lang, level, metricsJson);
    }

    private static final java.util.regex.Pattern TOKEN = java.util.regex.Pattern.compile("[a-zA-Z']+");

    /** 分词（VocabStep.wordFreq 同口径）：[a-zA-Z']+、去首尾撇号、长度≥2、须含小写字母 */
    static List<Tok> tokenize(List<Cue> cues) {
        List<Tok> out = new ArrayList<>();
        for (Cue c : cues) {
            java.util.regex.Matcher m = TOKEN.matcher(c.t() == null ? "" : c.t());
            while (m.find()) {
                String raw = m.group();
                String w = raw.toLowerCase(Locale.ROOT).replaceAll("^'+|'+$", "");
                if (w.length() >= 2 && w.matches(".*[a-z].*")) {
                    out.add(new Tok(w, raw));
                }
            }
        }
        return out;
    }

    /**
     * #16A（2026-11-17）按句口径：ASR cue 是短语碎片，平均句长先合并成真句再算——
     * 句边界 = cue 文本句末标点（.!?…。！？）或 brk 强制边界或说话人变化。
     */
    static List<List<Cue>> mergeSentences(List<Cue> cues) {
        List<List<Cue>> out = new ArrayList<>();
        List<Cue> cur = new ArrayList<>();
        Integer curSpk = null;
        for (Cue c : cues) {
            String t = c.t() == null ? "" : c.t().trim();
            if (cur.isEmpty()) {
                curSpk = c.spk();
            }
            boolean spkChange = c.spk() != null && curSpk != null && !c.spk().equals(curSpk);
            cur.add(c);
            boolean end = Boolean.TRUE.equals(c.brk()) || spkChange
                    || t.endsWith(".") || t.endsWith("!") || t.endsWith("?")
                    || t.endsWith("…") || t.endsWith("。") || t.endsWith("！") || t.endsWith("？");
            if (end) {
                out.add(cur);
                cur = new ArrayList<>();
                curSpk = c.spk();
            } else if (c.spk() != null) {
                curSpk = c.spk();
            }
        }
        if (!cur.isEmpty()) {
            out.add(cur);
        }
        return out;
    }

    /**
     * cue 语音时长并集（#24① 2026-11-19）：豆包 ASR 相邻 cue 端点大面积交叠（988468 实测 401/453 条重叠、
     * 最大回跳 4.6s），逐条累加 speechSec 虚高 1.77 倍 → wpm 虚低误触发慢语速 −1 把 B1 拉回 A2。
     * 区间按起点排序后沿时间轴合并重叠再累加；wpm 与 durationMin 两个修正项同时受益。
     */
    static double mergedSpeechSeconds(List<Cue> cues) {
        List<double[]> iv = new ArrayList<>();
        for (Cue c : cues) {
            if (c.e() > c.s()) {
                iv.add(new double[]{c.s(), c.e()});
            }
        }
        if (iv.isEmpty()) {
            return 0;
        }
        iv.sort(java.util.Comparator.comparingDouble(a -> a[0]));
        double total = 0;
        double curS = iv.get(0)[0];
        double curE = iv.get(0)[1];
        for (int i = 1; i < iv.size(); i++) {
            double s = iv.get(i)[0];
            double e = iv.get(i)[1];
            if (s > curE) {
                total += curE - curS;
                curS = s;
            }
            if (e > curE) {
                curE = e;
            }
        }
        return total + (curE - curS);
    }

    /**
     * MATTR（#27 2026-11-19，滑窗长度归一 TTR，Covington & McFall 2010）：500 词窗逐位滑动取 TTR 均值；
     * 文本不足一窗时退化为普通 TTR。抓「重复解释 vs 信息密集」型难度差异。落库观察，不进等级
     * （进级条件由 #25 验证集评估贡献后再定）。
     */
    static double mattrOf(List<Tok> toks) {
        return mattrOfStrings(toks.stream().map(Tok::lower).toList());
    }

    /** 日语 MATTR：按内容词原文计（日语无小写，surface 即词形） */
    static double mattrOfJa(List<JaText.Token> toks) {
        return mattrOfStrings(toks.stream().map(JaText.Token::surface).toList());
    }

    static double mattrOfStrings(List<String> words) {
        int n = words.size();
        if (n == 0) {
            return 0;
        }
        if (n <= MATTR_WINDOW) {
            java.util.Set<String> types = new java.util.HashSet<>(words);
            return (double) types.size() / n;
        }
        java.util.HashMap<String, Integer> cnt = new java.util.HashMap<>();
        for (int i = 0; i < MATTR_WINDOW; i++) {
            cnt.merge(words.get(i), 1, Integer::sum);
        }
        double sum = (double) cnt.size() / MATTR_WINDOW;
        for (int i = MATTR_WINDOW; i < n; i++) {
            String out = words.get(i - MATTR_WINDOW);
            String in = words.get(i);
            Integer c = cnt.merge(out, -1, Integer::sum);
            if (c == null || c <= 0) {
                cnt.remove(out);
            }
            cnt.merge(in, 1, Integer::sum);
            sum += (double) cnt.size() / MATTR_WINDOW;
        }
        return sum / (n - MATTR_WINDOW + 1);
    }

    /**
     * 从句密度（#27 2026-11-19）：从属词 token 数 / 合并后句数（轻量启发式零 NLP 依赖）。
     * 比纯句长更准（口语复句与 ASR 自我修正会污染句长信号）。落库观察，不进等级。
     */
    static double clauseDensity(List<Tok> toks, int sentCount) {
        if (sentCount <= 0 || toks.isEmpty()) {
            return 0;
        }
        int hit = 0;
        for (Tok t : toks) {
            if (SUBORDINATORS.contains(t.lower())) {
                hit++;
            }
        }
        return (double) hit / sentCount;
    }

    /** CEFR-J 等级串（A1..C2）→ band 序号；null/未收录返回 null */
    static Integer cefrBand(String level) {
        if (level == null) {
            return null;
        }
        for (int i = 0; i < LEVELS.length; i++) {
            if (LEVELS[i].equals(level)) {
                return i;
            }
        }
        return null;
    }

    /** 行内有效 rank：bnc/frq 取较小者（均空 → null） */
    static Integer minRank(RankRow row) {
        if (row.bnc() != null && (row.frq() == null || row.bnc() <= row.frq())) {
            return row.bnc();
        }
        return row.frq();
    }

    static boolean tagsBlank(String tags) {
        return tags == null || tags.isBlank();
    }

    /** tags 兜底带（考纲标签取最常用档；无标签 → C2(5)） */
    static int tagsBand(String tags) {
        int best = 5;
        if (!tagsBlank(tags)) {
            for (String t : tags.split("\\s+")) {
                Integer b = TAG_BAND.get(t.toLowerCase(Locale.ROOT));
                if (b != null && b < best) {
                    best = b;
                }
            }
        }
        return best;
    }

    /** exchange 0: 原形（形如 "p:scrolled/d:scrolled/0:scroll"）；无则 null */
    static String exchangeLemma(String exchange) {
        if (exchange == null || exchange.isBlank()) {
            return null;
        }
        for (String part : exchange.split("/")) {
            if (part.startsWith("0:")) {
                String lemma = part.substring(2).trim().toLowerCase(Locale.ROOT);
                return lemma.isEmpty() ? null : lemma;
            }
        }
        return null;
    }

    /** 单词 → 级别带：rank=min(bnc,frq)（均空时 tags 兜底，无 tags → C2） */
    static int bandOfRow(RankRow row) {
        Integer rank = minRank(row);
        if (rank != null) {
            return bandOfRank(rank);
        }
        return tagsBand(row.tag());
    }

    static int bandOfRank(int rank) {
        for (int i = 0; i < RANK_BANDS.length; i++) {
            if (rank <= RANK_BANDS[i]) {
                return i;
            }
        }
        return 5;
    }

    // ================= 数据读取 =================

    private String artifactPath(long taskId, String type) {
        TaskArtifact a = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId)
                .eq(TaskArtifact::getType, type));
        return a == null ? null : a.getPath();
    }

    /** vocab.json 词头表（词头还原候选源）：word→lemma 双侧小写，lemma 与词相同的不入表 */
    private Map<String, String> readVocabLemmas(long taskId) {
        String path = artifactPath(taskId, TaskArtifact.VOCAB);
        if (path == null || !Files.exists(Path.of(path))) {
            return Map.of();
        }
        try {
            JsonNode root = om.readTree(Path.of(path).toFile());
            Map<String, String> out = new HashMap<>();
            for (JsonNode w : root.path("words")) {
                String word = w.path("word").asText("").trim().toLowerCase(Locale.ROOT);
                String lemma = w.path("lemma").asText("").trim().toLowerCase(Locale.ROOT);
                if (!word.isEmpty() && !lemma.isEmpty() && !lemma.equals(word)) {
                    out.putIfAbsent(word, lemma);
                }
            }
            return out;
        } catch (Exception e) {
            log.warn("vocab.json 读取失败（词头还原退化为词典 exchange）: taskId={} -> {}", taskId, e.getMessage());
            return Map.of();
        }
    }
}
