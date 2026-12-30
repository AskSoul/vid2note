package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.AsrClient;
import com.vid2note.asr.CloudAsrClient;
import com.vid2note.asr.Cue;
import com.vid2note.asr.FillerFilter;
import com.vid2note.asr.Transcript;
import com.vid2note.asr.VolcanoAsrClient;
import com.vid2note.common.util.SrtUtil;
import com.vid2note.config.AppProperties;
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
import java.util.concurrent.TimeUnit;

/**
 * 步骤3：语音转写（F5）：调 FunASR Sidecar，产出 cues.json + subtitle.srt。
 * 分段进度经 Sidecar 回调 /internal/asr/progress 上报（62%→90%）。
 */
@Component
@Order(30)
public class TranscribeStep implements PipelineStep {

    private static final Logger log = LoggerFactory.getLogger(TranscribeStep.class);

    private final AsrClient asrClient;
    private final CloudAsrClient cloudAsrClient;
    private final VolcanoAsrClient volcanoAsrClient;
    private final com.vid2note.asr.BailianAsrClient bailianAsrClient;
    private final AppProperties props;
    private final ObjectMapper om;
    private final com.vid2note.learn.SentIdxRemapper sentIdxRemapper;
    private final TranscriptCjkFixer cjkFixer;

    public TranscribeStep(AsrClient asrClient, CloudAsrClient cloudAsrClient,
                          VolcanoAsrClient volcanoAsrClient,
                          com.vid2note.asr.BailianAsrClient bailianAsrClient,
                          AppProperties props, ObjectMapper om,
                          com.vid2note.learn.SentIdxRemapper sentIdxRemapper, TranscriptCjkFixer cjkFixer) {
        this.asrClient = asrClient;
        this.cloudAsrClient = cloudAsrClient;
        this.volcanoAsrClient = volcanoAsrClient;
        this.bailianAsrClient = bailianAsrClient;
        this.props = props;
        this.om = om;
        this.sentIdxRemapper = sentIdxRemapper;
        this.cjkFixer = cjkFixer;
    }

    @Override
    public String name() {
        return "transcribe";
    }

    @Override
    public boolean skip(TaskContext ctx) {
        return ctx.ops().hasArtifact(TaskArtifact.CUES);
    }

    @Override
    public void run(TaskContext ctx) {
        ctx.checkCancelled();
        String audio = ctx.ops().artifactPath(TaskArtifact.AUDIO);
        if (audio == null) {
            audio = ctx.ops().artifactPath(TaskArtifact.SOURCE);
        }
        if (audio == null) {
            throw new com.vid2note.common.exception.BizException("缺少待转写音频");
        }
        ctx.ops().status(TaskStatus.TRANSCRIBING, 62, "提交转写…");

        // 云端语音识别（用户自配）优先；失败自动回退本地 FunASR，保证任务可完成
        TaskContext.CloudAsr cloud = ctx.getCloudAsr();
        Transcript result;
        // FunASR 路径的说话人标记：主路径/回退路径按用户开关带说话人；尾部兜底不聚（短片段独立聚类无法对齐全片身份）
        boolean funasrDiarize = ctx.speakerDiarization();
        if (cloud != null && cloud.enabled()) {
            ctx.ops().status(TaskStatus.TRANSCRIBING, 62, "云端语音识别中…");
            try {
                if (cloud.isVolcano()) {
                    // 段级进度回调：并行段每完成一段即刷新「x/y 段」（62→88）；段线程并发回调，
                    // 乱序到达时只认更大的已完成数，防进度回退
                    java.util.concurrent.atomic.AtomicInteger reported =
                            new java.util.concurrent.atomic.AtomicInteger();
                    result = volcanoAsrClient.transcribe(Path.of(audio), cloud.apiKey(), cloud.baseUrl(),
                            ctx.speakerDiarization(), (done, total) -> {
                                if (done > reported.getAndSet(done)) {
                                    ctx.ops().status(TaskStatus.TRANSCRIBING,
                                            62 + (int) Math.round(26.0 * done / total),
                                            "云端语音识别中 " + done + "/" + total + " 段");
                                }
                            });
                } else if (cloud.isBailian()) {
                    // 百炼原生接口：后端切片并行，片级进度 62→88
                    java.util.concurrent.atomic.AtomicInteger reported =
                            new java.util.concurrent.atomic.AtomicInteger();
                    result = bailianAsrClient.transcribe(Path.of(audio), cloud.baseUrl(), cloud.apiKey(),
                            cloud.model(), (done, total) -> {
                                if (done > reported.getAndSet(done)) {
                                    ctx.ops().status(TaskStatus.TRANSCRIBING,
                                            62 + (int) Math.round(26.0 * done / total),
                                            "云端语音识别中 " + done + "/" + total + " 段");
                                }
                            });
                } else {
                    result = cloudAsrClient.transcribe(Path.of(audio), cloud.baseUrl(), cloud.apiKey(), cloud.model());
                }
            } catch (RuntimeException e) {
                log.warn("云端语音识别失败，回退本地 FunASR: taskId={}, {}", ctx.taskId(), e.getMessage());
                ctx.ops().status(TaskStatus.TRANSCRIBING, 62, "云端识别失败，回退本地转写…");
                result = asrClient.transcribe(audio, "zh", ctx.ops().progressCallbackUrl(), funasrDiarize);
            }
        } else {
            result = asrClient.transcribe(audio, "zh", ctx.ops().progressCallbackUrl(), funasrDiarize);
        }

        // 纯填充词长串过滤（海浪/哼唱等非语音转音，见 FillerFilter；仅新转写链路，存量展示路径不过滤防句下标漂移）
        List<Cue> cues = recoverMissingTail(audio, normalize(FillerFilter.dropRuns(result.cues())));
        // 火山 diarize 的 CAM++ 声纹二次聚类（2026-11-09）：豆包 SSD 对部分音频把两个真实说话人
        // 过碎成多类（实测两人对白 10 类）或尾部碎簇窗口外置空（末尾无徽标）——本地声纹全局聚类
        // 统一重排编号（阈值同 FunASR 引擎 0.72，副作用顺带消掉碎簇置空）；失败降级保留豆包原编号
        if (funasrDiarize && cloud != null && cloud.isVolcano()) {
            try {
                List<Cue> rc = asrClient.recluster(audio, cues);
                if (rc != null && !rc.isEmpty()) {
                    long spkCount = rc.stream().map(Cue::spk).filter(java.util.Objects::nonNull).distinct().count();
                    log.info("说话人二次聚类完成: taskId={}, cues={}, speakers={}", ctx.taskId(), rc.size(), spkCount);
                    cues = rc;
                }
            } catch (Exception e) {
                log.warn("说话人二次聚类失败（保留豆包原编号）: taskId={}, {}", ctx.taskId(), e.getMessage());
            }
        }
        // FunASR 声纹链路的聚类碎片兜底归并（火山路径已在 mergeDiarized+二次聚类内处理，不重复）
        if (funasrDiarize && (cloud == null || !cloud.isVolcano())) {
            cues = com.vid2note.asr.SpeakerMerge.dissolveFragmentClusters(cues);
        }
        // 英文文稿的中文碎片修复（豆包双语幻觉：少数片段输出中文语义翻译，见 TranscriptCjkFixer；
        // 仅替换文本不动时间轴/句序，收藏句下标零漂移；LLM 未配置或失败保留原文）
        cues = cjkFixer.fix(cues, ctx.getLlm(), ctx.taskId());
        // 英文句的全角标点归一（豆包对纯英文句也间歇输出全角句读；无 LLM 依赖，无条件执行）
        cues = TranscriptCjkFixer.normalizeAsciiPunct(cues);
        if (cues.isEmpty()) {
            throw new com.vid2note.common.exception.BizException("转写结果为空：音频中可能没有可识别的语音");
        }

        Path dir = Path.of(ctx.getTask().getFileDir());
        Path cuesPath = dir.resolve("cues.json");
        List<Cue> oldCues = readCuesQuietly(cuesPath);
        try {
            com.vid2note.common.util.AtomicFiles.writeString(cuesPath, om.writeValueAsString(cues));
            com.vid2note.common.util.AtomicFiles.writeString(dir.resolve("subtitle.srt"), SrtUtil.toSrt(cues));
        } catch (IOException e) {
            throw new IllegalStateException("转写产物写入失败", e);
        }
        ctx.ops().addArtifact(TaskArtifact.CUES, dir.resolve("cues.json").toString());
        ctx.ops().addArtifact(TaskArtifact.SRT, dir.resolve("subtitle.srt").toString());
        // 重生成文稿后句子边界重排：把按下标（sentIdx）持久化的收藏/笔记重映射，防止错位
        sentIdxRemapper.remap(ctx.getTask().getUserId(), ctx.taskId(), oldCues, cues);

        if (result.duration() != null) {
            ctx.ops().updateMeta(null, null, result.duration());
        }
        ctx.ops().status(TaskStatus.TRANSCRIBING, 90, "转写完成，共 " + cues.size() + " 句");
        log.info("转写完成: taskId={}, cues={}", ctx.taskId(), cues.size());
    }

    /** 过滤纯标点/空白 cue（原型同款处理，文稿更干净） */
    public static List<Cue> filterPunctuation(List<Cue> cues) {
        List<Cue> out = new ArrayList<>();
        for (Cue c : cues) {
            if (c == null || c.t() == null) {
                continue;
            }
            String body = c.t().replaceAll("[\\p{P}\\p{S}\\p{Z}\\s]", "");
            if (!body.isEmpty()) {
                out.add(new Cue(c.s(), c.e(), c.t().trim(), c.spk()));
            }
        }
        return out;
    }

    /** 转写尾部空洞兜底的触发阈值与规模上限（实测 5.5s 的片尾感谢语也会被整段漏掉，阈值取 3s） */
    private static final double TAIL_RECOVER_GAP_SECONDS = 3.0;
    private static final double MAX_TAIL_RECOVER_SECONDS = 600.0;

    /**
     * 转写尾部空洞兜底（通用，所有引擎）：豆包实测会确定性吞掉结尾（38s 音频只回前 24.7s，
     * 把尾巴单独喂它也出 0 字；本地 FunASR 同一音频识别正常）。已识别末端与音频末尾空缺
     * 超过阈值时，抽出尾巴转 16k wav 交给本地 FunASR 补齐。尽力而为：任何失败只记日志。
     */
    /** 读替换前的旧 cues（重映射收藏/笔记用）；不存在或损坏返回 null */
    private List<Cue> readCuesQuietly(Path p) {
        try {
            if (!Files.exists(p)) {
                return null;
            }
            return om.readValue(p.toFile(), new com.fasterxml.jackson.core.type.TypeReference<List<Cue>>() {
            });
        } catch (Exception e) { log.debug("读取已有转写结果失败，重新转写: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private List<Cue> recoverMissingTail(String audio, List<Cue> cues) {        try {
            double duration = probeDuration(audio);
            double lastEnd = cues.isEmpty() ? 0.0 : cues.get(cues.size() - 1).e();
            double gap = duration - lastEnd;
            if (gap <= TAIL_RECOVER_GAP_SECONDS || gap > MAX_TAIL_RECOVER_SECONDS) {
                return cues;
            }
            double base = Math.max(0, lastEnd - 0.05);
            Path tail = Path.of(audio).getParent().resolve("tail_recover.wav");
            Process p = new ProcessBuilder(props.getFfmpegBin(), "-y", "-hide_banner", "-loglevel", "error",
                    "-ss", String.valueOf(base), "-i", audio, "-vn", "-ac", "1", "-ar", "16000",
                    "-c:a", "pcm_s16le", tail.toString()).start();
            if (!p.waitFor(5, TimeUnit.MINUTES) || p.exitValue() != 0) {
                p.destroyForcibly();
                throw new IllegalStateException("尾部音频抽取失败 exit=" + p.exitValue());
            }
            try {
                Transcript tailResult = asrClient.transcribe(tail.toString(), "zh", null, false);
                List<Cue> out = new ArrayList<>(cues);
                int added = 0;
                for (Cue c : normalize(FillerFilter.dropRuns(tailResult.cues()))) {
                    Cue shifted = new Cue(Math.round((c.s() + base) * 100) / 100.0,
                            Math.round((c.e() + base) * 100) / 100.0, c.t(), c.spk());
                    if (!out.isEmpty() && shifted.s() < out.get(out.size() - 1).e() - 0.05) {
                        continue; // 与主结果重叠区去重
                    }
                    out.add(shifted);
                    added++;
                }
                if (added > 0) {
                    log.info(String.format("转写尾部空洞兜底: 音频%.1fs 仅识别到%.1fs，FunASR 从%.1fs 补 %d 句",
                            duration, lastEnd, base, added));
                    return out;
                }
            } finally {
                Files.deleteIfExists(tail);
            }
        } catch (Exception e) {
            log.warn("转写尾部空洞兜底失败（忽略）: {}", e.getMessage());
        }
        return cues;
    }

    /** 探测音频时长（解析 ffmpeg -i 的 Duration 行，秒） */
    private double probeDuration(String audio) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(props.getFfmpegBin(), "-hide_banner", "-i", audio).start();
        String err;
        try (var in = p.getErrorStream()) {
            err = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        if (!p.waitFor(1, TimeUnit.MINUTES)) {
            p.destroyForcibly(); // ffmpeg 挂死不再泄漏进程
            throw new IllegalStateException("探测音频时长超时");
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("Duration:\\s*(\\d+):(\\d+):(\\d+\\.?\\d*)").matcher(err);
        if (!m.find()) {
            throw new IllegalStateException("无法探测音频时长");
        }
        return Integer.parseInt(m.group(1)) * 3600 + Integer.parseInt(m.group(2)) * 60
                + Double.parseDouble(m.group(3));
    }

    /**
     * 长句拆分/碎片合并阈值（显示宽度单位：全角=1、半角=0.5）。
     * 单行容量 24 ≈ 播放器 AI 字幕浮层一行的汉字位（实测约 25 个汉字）；英文按字符数 1:1
     * 计宽会过度拆分（26 个字母仅占约 13 汉字位）。规整后任何 cue 都不超单行，显示不折行。
     */
    private static final double MAX_CUE_SECONDS = 12.0;
    private static final double MAX_CUE_WIDTH = 24.0;
    /** 宽度 ≤ 此值的 cue 视为碎片（豆包英文的单词级 utterance：achieve. / it. / day.），优先并入相邻句 */
    private static final double TINY_WIDTH = 6.0;
    /** 相邻句间隔超过该停顿视为话题边界，不合并 */
    private static final double MAX_MERGE_GAP_SECONDS = 2.0;
    /** 小数劈开判定的无缝上限：cue 间隙小于此值才可能是小数被切（真句间必有换气停顿） */
    private static final double DECIMAL_SPLIT_MAX_GAP_SECONDS = 0.3;

    private static final java.util.regex.Pattern SENTENCE_BREAK =
            java.util.regex.Pattern.compile("(?<=[,，;；。.!？?])\\s*");

    /**
     * 句末标点（可带收尾引号/括号）后的断句位置。在碎片合并前执行，保证句末标点只会落在
     * cue 结尾——碎片合并据此禁止跨句拼接，播放器文稿也能按标点重组出完整句子显示。
     * 半角句点属于句末标点（英文），但小数/版本号的点（"3.5"）不算——后跟数字时不断句。
     */
    private static final String SENTENCE_FINAL_CHARS = "。！？!?….";
    private static final String CLOSING_QUOTE_CHARS = "”’\"』」）)]】〕〉》";

    /** 文本是否以句末标点（可带收尾引号/括号）结尾——是则视为一句话结束 */
    private static final java.util.regex.Pattern SENTENCE_FINAL_TAIL =
            java.util.regex.Pattern.compile("[.。！？!?…][" + java.util.regex.Pattern.quote(CLOSING_QUOTE_CHARS) + "]{0,3}$");

    static boolean endsSentenceFinal(String t) {
        return SENTENCE_FINAL_TAIL.matcher(t == null ? "" : t.trim()).find();
    }

    /**
     * 小数被 cue 边界劈开（豆包把 "0.01" 切成 "…就0."+"01…" 两条无缝 utterance）：
     * prev 以「数字+句点」结尾且 next 以数字开头、且两条无缝（gap&lt;0.3s——说话人在小数
     * 中间不停顿；"…at 3."+"5 seconds…" 这类带停顿的真句末不误并）时，prev 结尾的句点
     * 是小数点而非句末，句界守卫要放行、拼接不补空格（"0."+"01" → "0.01"）。
     */
    static boolean decimalSplitAcrossCues(String prev, String next, double gapSeconds) {
        if (prev == null || next == null || gapSeconds >= DECIMAL_SPLIT_MAX_GAP_SECONDS) {
            return false;
        }
        String p = prev.trim();
        String n = next.trim();
        return p.length() >= 2 && !n.isEmpty()
                && p.charAt(p.length() - 1) == '.'
                && Character.isDigit(p.charAt(p.length() - 2))
                && Character.isDigit(n.charAt(0));
    }

    /**
     * 字幕规整统一入口（转写/平台字幕直读/播放器读取存量数据共用）：
     * 过纯标点 → 句子切分（句末标点只落 cue 结尾）→ 长句切分（保证单行）→ 碎片合并（不跨句）。
     */
    public static List<Cue> normalize(List<Cue> cues) {
        return mergeShortCues(splitLongCues(splitSentences(filterPunctuation(cues))));
    }

    /** 显示宽度：CJK/全角记 1，半角记 0.5 */
    static double width(String text) {
        double w = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean full = (c >= 0x2E80 && c <= 0x9FFF) || (c >= 0xAC00 && c <= 0xD7AF)
                    || (c >= 0xFF00 && c <= 0xFFEF);
            w += full ? 1 : 0.5;
        }
        return w;
    }

    /**
     * 句子切分：把含句末标点（。！？等）的 cue 按句切成一句一条，时间按字符占比线性分配
     * （误差 <1s，跳转无感）。ASR 常把两句话拼在一条 utterance 里（「……显出来。不知道……」），
     * 不切的话跨句合并会把多句黏成一条，文稿永远凑不出完整句。
     */
    public static List<Cue> splitSentences(List<Cue> cues) {
        List<Cue> out = new ArrayList<>();
        for (Cue c : cues) {
            if (c == null || c.t() == null) {
                continue;
            }
            List<String> parts = splitBySentenceEnd(c.t());
            if (parts.size() <= 1) {
                out.add(c);
                continue;
            }
            out.addAll(allocateByCharRatio(c, parts));
        }
        return out;
    }

    /** 在句末标点（其后连续的句末标点/收尾引号一并跟随）之后断句；文本末尾的标点不断 */
    private static List<String> splitBySentenceEnd(String t) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        int i = 0;
        int n = t.length();
        while (i < n) {
            if (isSentenceFinal(t.charAt(i))) {
                int punctStart = i;
                i++;
                while (i < n && (isSentenceFinal(t.charAt(i)) || isClosingQuote(t.charAt(i)))) {
                    i++;
                }
                // 小数/版本号的点（"3.5"）不是句末：句点后紧跟数字时不断句
                if (t.charAt(punctStart) == '.' && i < n && Character.isDigit(t.charAt(i))) {
                    continue;
                }
                // 缩写的点不是句末：首字母缩写（"C. S. Lewis"的 C. / S.）、称谓缩写（Mr. Dr. 等）后不断句，
                // 否则人名/缩写被劈成 C. / S. / Lewis… 三条假句子
                if (t.charAt(punctStart) == '.' && isAbbrevDot(t, punctStart)) {
                    continue;
                }
                if (i >= n) {
                    break; // 标点已到文本末尾，后面没有新句子
                }
                int end = i;
                while (end < n && Character.isWhitespace(t.charAt(end))) {
                    end++;
                }
                parts.add(t.substring(start, end));
                start = end;
                i = end;
            } else {
                i++;
            }
        }
        if (start < n) {
            parts.add(t.substring(start));
        }
        return parts;
    }

    private static boolean isSentenceFinal(char c) {
        return SENTENCE_FINAL_CHARS.indexOf(c) >= 0;
    }

    /** 常见称谓/缩写词（小写）：后跟空格+任意词也不当作句末（"etc." 等可自然结句的不入列） */
    private static final java.util.Set<String> TITLE_ABBREVS = java.util.Set.of(
            "mr", "mrs", "ms", "miss", "dr", "prof", "sr", "jr", "rev", "hon", "gen", "col", "sgt",
            "capt", "lt", "sen", "gov", "pres", "rep", "mt", "no", "vs", "ave");

    /**
     * 句点（t.charAt(punctStart)=='.'）前是否为缩写点：
     * - 首字母缩写链（token 形如 "C.S" "U.S" "J.K"）——必为缩写；
     * - 单字母（"C"）——后跟大写词才保护（"C. S. Lewis"；"plan B. We left" 这类真句末会误黏，可接受）；
     * - 称谓缩写（Mr/Dr/Prof 等，大小写不限——部分平台字幕全小写）。
     */
    private static boolean isAbbrevDot(String t, int punctStart) {
        int i = punctStart - 1;
        while (i >= 0 && (isAsciiLetter(t.charAt(i)) || t.charAt(i) == '.')) {
            i--;
        }
        String token = t.substring(i + 1, punctStart);
        if (token.isEmpty()) {
            return false;
        }
        boolean asciiOnly = true;
        boolean hasDot = false;
        for (int k = 0; k < token.length(); k++) {
            char ch = token.charAt(k);
            if (ch == '.') {
                hasDot = true;
                continue;
            }
            if (!isAsciiLetter(ch)) {
                asciiOnly = false;
                break;
            }
        }
        if (asciiOnly && hasDot) {
            return true; // "C.S" / "U.S" 缩写链
        }
        if (asciiOnly && token.length() == 1) {
            int j = punctStart + 1;
            while (j < t.length() && Character.isWhitespace(t.charAt(j))) {
                j++;
            }
            return j < t.length() && Character.isUpperCase(t.charAt(j));
        }
        return TITLE_ABBREVS.contains(token.toLowerCase());
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static boolean isClosingQuote(char c) {
        return CLOSING_QUOTE_CHARS.indexOf(c) >= 0;
    }

    /** 按字符占比把 cue 的时长线性分配给切分后的各段（rounding 保留两位）；说话人沿用源 cue（同一条 utterance 必为同一人） */
    private static List<Cue> allocateByCharRatio(Cue c, List<String> parts) {
        int total = 0;
        for (String p : parts) {
            total += p.length();
        }
        if (total == 0) {
            return List.of(c);
        }
        List<Cue> out = new ArrayList<>();
        double pos = c.s();
        double dur = c.e() - c.s();
        for (String p : parts) {
            if (p.isBlank()) {
                continue;
            }
            double s = pos;
            double e = pos + dur * p.length() / (double) total;
            out.add(new Cue(Math.round(s * 100) / 100.0, Math.round(e * 100) / 100.0, p.trim(), c.spk()));
            pos = e;
        }
        return out;
    }

    /**
     * 长句拆分：豆包等引擎会把整段副歌合成一条（十几秒一条），点击跳转粒度太粗，字幕浮层也会折成多行。
     * 超过阈值时按句内标点切成小句（无标点超宽段硬切兜底），时间按字符占比线性分配（误差 <1s，跳转无感）。
     */
    public static List<Cue> splitLongCues(List<Cue> cues) {
        List<Cue> out = new ArrayList<>();
        for (Cue c : cues) {
            out.addAll(splitCue(c));
        }
        return out;
    }

    private static List<Cue> splitCue(Cue c) {
        if (c == null || c.t() == null) {
            return List.of();
        }
        double dur = c.e() - c.s();
        String t = c.t();
        if (dur <= MAX_CUE_SECONDS && width(t) <= MAX_CUE_WIDTH) {
            return List.of(c);
        }
        // 先按句内标点切；切完仍超宽的段（B站字幕常整行无标点）硬切兜底
        List<String> parts = new ArrayList<>();
        for (String p : SENTENCE_BREAK.split(t)) {
            if (width(p) > MAX_CUE_WIDTH) {
                parts.addAll(hardCut(p));
            } else {
                parts.add(p);
            }
        }
        if (parts.size() < 2) {
            return List.of(c);
        }
        return allocateByCharRatio(c, parts);
    }

    /**
     * 碎片合并（两遍）：豆包会把英文切成单词级 utterance（"achieve." 独占一条），中文也有句尾小碎片。
     * 第一遍把碎片 cue 并入相邻句——优先并回前句（用户所见碎片均为句尾词，前句装得下就不动它），
     * 前句装不下再并向后句；第二遍常规填行，相邻短句合计不超单行就合并。
     * 只做单行内合并，合并结果同样不折行；跨停顿（话题边界）不合；跨句末标点不合（句子边界必为 cue 边界）。
     * 先于合并折叠引擎输出的连续空白（"your  life" → "your life"）。
     */
    public static List<Cue> mergeShortCues(List<Cue> cues) {
        List<Cue> cs = new ArrayList<>();
        for (Cue c : cues) {
            if (c == null || c.t() == null) {
                continue;
            }
            String t = c.t().replaceAll("\\s{2,}", " ").trim();
            if (!t.isEmpty()) {
                cs.add(new Cue(c.s(), c.e(), t, c.spk()));
            }
        }
        cs = attachTinyCues(cs);
        List<Cue> out = new ArrayList<>();
        for (Cue c : cs) {
            if (!out.isEmpty()) {
                Cue prev = out.get(out.size() - 1);
                String joined = join(prev.t(), c.t());
                boolean sentenceBoundary = sentenceBoundaryBetween(prev.t(), c.t(), c.s() - prev.e());
                if (width(joined) <= MAX_CUE_WIDTH && c.s() - prev.e() <= MAX_MERGE_GAP_SECONDS
                        && !sentenceBoundary && sameSpeaker(prev, c)) {
                    out.set(out.size() - 1, new Cue(prev.s(), Math.max(prev.e(), c.e()), joined, prev.spk()));
                    continue;
                }
            }
            out.add(c);
        }
        return out;
    }

    /** 两 cue 是否可视为同一说话人：都无说话人信息（普通转写）或编号相同；说话人分离开启时禁止跨人合并 */
    private static boolean sameSpeaker(Cue a, Cue b) {
        return java.util.Objects.equals(a.spk(), b.spk());
    }

    /** 两 cue 之间是否真句边界：句末标点结尾，且非小数劈开、非首字母缩写（"C." + "S. Lewis…" 要并回去） */
    private static boolean sentenceBoundaryBetween(String prevT, String nextT, double gap) {
        if (!endsSentenceFinal(prevT)) {
            return false;
        }
        if (endsInitials(prevT)) {
            return false;
        }
        return !decimalSplitAcrossCues(prevT, nextT, gap);
    }

    /** 尾 token 是否首字母缩写（"C." / "C.S." / "U.S."）：句点属于缩写而非句末 */
    private static boolean endsInitials(String t) {
        String trim = t.trim();
        int lastSpace = trim.lastIndexOf(' ');
        String token = trim.substring(lastSpace + 1);
        if (token.length() < 2 || !token.endsWith(".")) {
            return false;
        }
        String body = token.substring(0, token.length() - 1); // 去掉结尾句点："C" / "C.S" / "U.S"
        if (body.isEmpty()) {
            return false;
        }
        boolean asciiOnly = true;
        int letters = 0;
        int runs = 0;
        boolean prevDot = true; // 串首视作点边界，统计字母段数
        for (int k = 0; k < body.length(); k++) {
            char ch = body.charAt(k);
            if (ch == '.') {
                prevDot = true;
                continue;
            }
            if (!isAsciiLetter(ch)) {
                asciiOnly = false;
                break;
            }
            if (prevDot) {
                runs++;
            }
            letters++;
            prevDot = false;
        }
        return asciiOnly && letters == runs && letters >= 1; // 每段字母都只有 1 个（首字母缩写）
    }

    /** 第一遍：碎片 cue（≤TINY_WIDTH）向前句并入，装不下再并向后句；句末标点处不得跨句（小数劈开除外）；跨说话人不并 */
    private static List<Cue> attachTinyCues(List<Cue> cs) {
        for (int i = 0; i < cs.size(); i++) {
            Cue c = cs.get(i);
            if (width(c.t()) > TINY_WIDTH) {
                continue;
            }
            if (i > 0 && !sentenceBoundaryBetween(cs.get(i - 1).t(), c.t(), c.s() - cs.get(i - 1).e())
                    && sameSpeaker(cs.get(i - 1), c)) {
                Cue prev = cs.get(i - 1);
                if (width(join(prev.t(), c.t())) <= MAX_CUE_WIDTH
                        && c.s() - prev.e() <= MAX_MERGE_GAP_SECONDS) {
                    cs.set(i - 1, new Cue(prev.s(), Math.max(prev.e(), c.e()), join(prev.t(), c.t()), prev.spk()));
                    cs.remove(i);
                    i--;
                    continue;
                }
            }
            if (i + 1 < cs.size()
                    && !sentenceBoundaryBetween(c.t(), cs.get(i + 1).t(), cs.get(i + 1).s() - c.e())
                    && sameSpeaker(c, cs.get(i + 1))) {
                Cue next = cs.get(i + 1);
                if (width(join(c.t(), next.t())) <= MAX_CUE_WIDTH
                        && next.s() - c.e() <= MAX_MERGE_GAP_SECONDS) {
                    cs.set(i, new Cue(c.s(), Math.max(c.e(), next.e()), join(c.t(), next.t()), c.spk()));
                    cs.remove(i + 1);
                    i--; // 合并块可能仍是碎片（连续单词），下一轮重查自身
                }
            }
        }
        return cs;
    }

    /** 无标点超宽段硬切成 ≤MAX_CUE_WIDTH 的近等宽块；有空格（英文）时优先在空格处断开，避免切进单词 */
    private static List<String> hardCut(String text) {
        int n = (int) Math.ceil(width(text) / MAX_CUE_WIDTH);
        int approx = Math.max(1, (int) Math.ceil(text.length() / (double) n));
        List<String> out = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = (int) Math.min((long) start + approx, text.length());
            if (end < text.length()) {
                int space = text.lastIndexOf(' ', end - 1);
                if (space > start) {
                    end = space;
                }
            }
            out.add(text.substring(start, end));
            start = end;
        }
        return out;
    }

    /**
     * 合并小句：前句以 ASCII 字符（字母/数字/句读标点）结尾且后句以 ASCII 字母开头时补空格
     * （"busy."+"Pack" → "busy. Pack"），中文两侧直接连接；小数续接（"0."+"01"）不补空格。
     */
    private static String join(String prev, String next) {
        char last = prev.charAt(prev.length() - 1);
        char first = next.charAt(0);
        boolean decimalJoin = last == '.' && Character.isDigit(first);
        boolean needSpace = !decimalJoin && last < 128 && !Character.isWhitespace(last)
                && Character.isLetterOrDigit(first) && first < 128;
        return (prev + (needSpace ? " " : "") + next).trim();
    }
}
