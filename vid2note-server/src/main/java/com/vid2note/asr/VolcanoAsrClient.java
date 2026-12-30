package com.vid2note.asr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.RetrySupport;
import com.vid2note.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
/**
 * 火山豆包流式语音识别（doubao-seed-asr-2.0，SAUC 大模型协议）。
 * 火山 Agent/Coding Plan 订阅的语音资源走 plan 专属端点，非 OpenAI 兼容协议，需独立适配器。
 *
 * 协议（官方文档《大模型流式语音识别 API》）：
 * - 鉴权头：X-Api-App-Key(AppID) / X-Api-Access-Key(Access Token) / X-Api-Resource-Id(volc.seedasr.sauc.duration)
 * - 4 字节帧头：[0]=0x11(协议版本+头长) [1]=消息类型<<4|标志 [2]=序列化<<4|压缩 [3]=保留
 *   full request=0x10 / audio-only=0x20 / 服务端响应=0x90 / 错误=0xF0；JSON=0x1 / gzip=0x1
 * - audio-only payload：4 字节 big-endian 序号 + 音频分片，整体 gzip；最后一片序号取负
 * - 响应 JSON：{result:{text, utterances:[{start_time,end_time,text,additions:{speaker_id}}]}}（毫秒，
 *   说话人分离开启时 utterance 带 additions.speaker_id 编号字符串；官方 HTTP 标准版文档口径为 additions.speaker）
 * - 音频要求：wav/mp3，16kHz，单连接 ≤30min → 超长音频先 ffmpeg 切段并行识别后拼接时间轴。
 *   段长自适应：段数恰好铺满一波并行连接（见 SEGMENT_SECONDS/SEGMENT_PARALLELISM）——单连接
 *   服务端处理 ~6x 实时是瓶颈，段越小越能吃满并行度（实测 ≤40min 视频从恒定 ~110s 降到 ~50s）；
 *   相邻段一律加 30s 重叠——豆包的说话人聚类按请求独立编号，重叠区里两段对同一 utterance 的
 *   识别结果给出「段A说话人X = 段B说话人Y」等价关系，合并时并查集统一为全局编号；普通转写同样
 *   受益：跨界 utterance 在相邻段保持完整，时序配对去重后段边界不再截句
 */
@Service
public class VolcanoAsrClient {

    private static final Logger log = LoggerFactory.getLogger(VolcanoAsrClient.class);

    /** Plan 订阅默认端点（非 Plan 普通开通填 wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_nostream） */
    public static final String DEFAULT_ENDPOINT =
            "wss://openspeech.bytedance.com/api/v3/plan/sauc/bigmodel_nostream";
    private static final String RESOURCE_ID = "volc.seedasr.sauc.duration";
    /** 单连接音频上限 30min；段长上限 600s——段数少连接开销小，作自适应段长的天花板 */
    private static final int SEGMENT_SECONDS = 600;
    /** 段长下限 240s：保证 30s 重叠占比 ≤12.5%（重叠只为跨界句完整+说话人对齐，占比过高纯浪费） */
    private static final int MIN_SEGMENT_SECONDS = 240;
    /** 说话人分离时相邻段的重叠秒数：重叠区文本对齐给跨段说话人并查集提供等价关系，顺带修复段边界截断 utterance */
    private static final double SEG_OVERLAP_SECONDS = 30;
    /** 16k mono s16le 裸 PCM 每秒字节数（切段/重叠区字节拼接的对齐单位） */
    private static final long PCM_BYTES_PER_SECOND = 32_000;
    /** 分段数安全上限（防异常音频），超出直接报错 */
    private static final int MAX_SEGMENTS = 400;
    /** 段间并行识别连接数（同 Key 8 路并发实测全通且延迟无劣化，取 6 留多任务并发余量；
     *  服务端若限并发会以识别错误暴露→段级重试/回退兜底） */
    private static final int SEGMENT_PARALLELISM = 6;
    private static final int CHUNK_SIZE = 16 * 1024;
    /** 发送节流间隔：每片 16KB≈0.5s 音频，50ms≈10 倍速灌入（原 100ms=5 倍速是转写耗时大头，12min 音频仅发送就要 144s） */
    private static final long CHUNK_SLEEP_MS = 50;
    /** 单段识别总超时 */
    private static final long TIMEOUT_SECONDS = 300;
    /** 连通性测试总超时（正常 1~2s 内出首个结果帧，30s 已极宽裕） */
    private static final long TEST_TIMEOUT_SECONDS = 30;
    /** 音频发完后，服务端连续该时长未推帧且已有结果 → 视为定稿（服务端不主动关连接） */
    private static final long IDLE_FINISH_MS = 10_000;
    /** audio_info 已覆盖全段（服务端处理完所有音频）时，末帧后再等这么久即收尾（只可能有标点级重排） */
    private static final long COVERAGE_FINISH_MS = 1_500;

    private final AppProperties props;
    private final ObjectMapper om;
    private final HttpClient wsHttpClient = HttpClient.newBuilder().build();

    public VolcanoAsrClient(AppProperties props, ObjectMapper om) {
        this.props = props;
        this.om = om;
    }

    public record Credentials(String appKey, String apiKey) {
    }

    /**
     * apiKey 兼容两种填法：
     * 单值 = 新版方舟 API Key（X-Api-Key 单头鉴权，Agent/Coding Plan 用户）；
     * "AppID:Token" = 旧版语音控制台应用（X-Api-App-Key + X-Api-Access-Key 组合）。
     */
    public static Credentials parseKey(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new BizException("请先在设置中配置火山豆包语音识别的 API Key");
        }
        String v = apiKey.trim();
        int i = v.indexOf(':');
        if (i > 0 && i < v.length() - 1) {
            return new Credentials(v.substring(0, i).trim(), v.substring(i + 1).trim());
        }
        return new Credentials(null, v);
    }

    /**
     * 转写主入口：audioPath 为共享卷内音频（m4a 等），内部转 16k PCM 并切段。
     * endpoint 为空时用 Plan 默认端点。失败抛 BizException（由 TranscribeStep 回退本地转写）。
     */
    public Transcript transcribe(Path audio, String apiKey, String endpoint) {
        return transcribe(audio, apiKey, endpoint, false, null);
    }

    /**
     * 说话人分离转写（diarize=true）：请求加 enable_speaker_info+ssd_version=200，各段独立聚类
     * 出说话人编号、段间按重叠区对齐统一。失败（非鉴权类）自动降级普通转写——文稿不丢，只是无说话人。
     * segProgress 为段级进度回调 (已完成段数, 总段数)，每段识别成功即触发，可为 null。
     */
    public Transcript transcribe(Path audio, String apiKey, String endpoint, boolean diarize,
                                 java.util.function.BiConsumer<Integer, Integer> segProgress) {
        if (!diarize) {
            return transcribe(audio, apiKey, endpoint, false, false, false, segProgress);
        }
        try {
            return transcribe(audio, apiKey, endpoint, false, false, true, segProgress);
        } catch (BizException e) {
            String msg = String.valueOf(e.getMessage());
            if (msg.contains("401") || msg.contains("403")) {
                throw e; // 鉴权失败重跑也无意义
            }
            log.warn("豆包说话人分离转写失败，降级普通转写: {}", e.getMessage());
            return transcribe(audio, apiKey, endpoint, false, false, false, segProgress);
        }
    }

    /**
     * testMode=true 连通性测试快速路径：Plan 端点无定稿帧也不主动关连接，正式转写只能靠
     * IDLE_FINISH_MS 空闲 10s 判定收尾；而测试只关心「鉴权通过、服务端确在出识别结果」，
     * 收到首个结果帧即可判定连通并返回，不必陪等 10s 空闲（否则测试恒 >11s）。
     */
    private Transcript transcribe(Path audio, String apiKey, String endpoint, boolean allowEmpty,
                                  boolean testMode, boolean diarize,
                                  java.util.function.BiConsumer<Integer, Integer> segProgress) {
        Credentials cred = parseKey(apiKey);
        String url = endpoint == null || endpoint.isBlank() ? DEFAULT_ENDPOINT : endpoint.trim();
        Path dir = null;
        java.util.concurrent.atomic.AtomicInteger framesSeen = new java.util.concurrent.atomic.AtomicInteger();
        try {
            // 测试音频（裸 PCM 静音）本身就是单段，跳过探测/切段省 2 次 ffmpeg 进程
            dir = testMode ? null : Files.createTempDirectory("volc_asr_");
            List<Segment> segments = testMode
                    ? List.of(new Segment(audio, 0))
                    : toAudioSegments(audio, dir);
            String format = extOf(segments.get(0).file());
            // 段间并行识别：各段独立 WebSocket 连接，服务端按音频时长计费不受影响；
            // 任一段失败（非鉴权类）段级重试 3 次，任一段最终失败则整体失败（由 TranscribeStep 回退本地转写）
            ExecutorService pool = Executors.newFixedThreadPool(
                    Math.min(segments.size(), SEGMENT_PARALLELISM), r -> {
                        Thread t = new Thread(r, "volc-asr-seg");
                        t.setDaemon(true);
                        return t;
                    });
            List<List<Cue>> perSeg = new ArrayList<>();
            try {
                java.util.concurrent.atomic.AtomicInteger segDone = new java.util.concurrent.atomic.AtomicInteger();
                List<java.util.concurrent.CompletableFuture<List<Cue>>> futures = new ArrayList<>();
                for (Segment seg : segments) {
                    java.util.concurrent.CompletableFuture<List<Cue>> f = java.util.concurrent.CompletableFuture
                            .supplyAsync(() -> recognizeWithRetry(seg.file(), cred, url, format,
                                    seg.start(), framesSeen, diarize, testMode), pool);
                    // 段级进度：每段识别成功即上报 (done, total)，调用方刷新「x/y 段」
                    f.whenComplete((r, e) -> {
                        if (e == null && segProgress != null) {
                            segProgress.accept(segDone.incrementAndGet(), segments.size());
                        }
                    });
                    futures.add(f);
                }
                for (java.util.concurrent.CompletableFuture<List<Cue>> f : futures) {
                    try {
                        perSeg.add(f.join());
                    } catch (java.util.concurrent.CompletionException e) {
                        Throwable c = e.getCause() == null ? e : e.getCause();
                        if (c instanceof BizException be) {
                            throw be;
                        }
                        throw new BizException("豆包语音识别失败: " + rootMessage(c));
                    }
                }
            } finally {
                pool.shutdownNow();
            }
            // 统一时序配对去重合并：重叠区里同一 utterance 的多份拷贝只保留最完整一份；
            // 说话人分离时顺带做跨段说话人并查集归一（无说话人信息时 union 自动跳过，行为不变）
            if (diarize) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < perSeg.size(); i++) {
                    java.util.Map<Integer, Integer> d = new java.util.TreeMap<>();
                    for (Cue c : perSeg.get(i)) {
                        if (c.spk() != null) {
                            d.merge(c.spk(), 1, Integer::sum);
                        }
                    }
                    sb.append(" 段").append(i).append("=").append(d);
                }
                log.info("豆包各段原始说话人分布:{}", sb);
            }
            List<Cue> cues = new ArrayList<>(mergeDiarized(perSeg));
            if (cues.isEmpty()) {
                if (allowEmpty) {
                    return new Transcript(0.0, cues);
                }
                throw new BizException("豆包识别返回为空（收到 " + framesSeen.get() + " 帧响应）：音频中可能没有可识别的语音");
            }
            cues.sort(Comparator.comparingDouble(Cue::s));
            long speakers = cues.stream().map(Cue::spk).filter(java.util.Objects::nonNull).distinct().count();
            log.info("豆包语音识别完成: segments={}, cues={}, speakers={}", segments.size(), cues.size(), speakers);
            double duration = cues.get(cues.size() - 1).e();
            return new Transcript(duration, cues);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("豆包语音识别失败: " + rootMessage(e));
        } finally {
            if (dir != null) {
                cleanup(dir);
            }
        }
    }

    /**
     * 连通性测试：0.5s 数字静音（裸 PCM）走一遍真实链路。
     * 快路径三件套（实测全程 ~0.7s）：① 静音=16000 个零字节直接写文件（原 ffmpeg 生成）；②
     * testMode 跳过探测/切段（原走完整切段管线）；③ testMode 传入 recognizeSegment——
     * **原 recognizeWithRetry 硬编码 testMode=false，测试模式从未生效**，收尾按正式转写的
     * 覆盖判定多等 COVERAGE_FINISH_MS=1.5s（实测恒 ~2s 的大头）；现在收到任何服务端帧
     * （ack/识别帧，鉴权失败走 0x0F 错误帧）即判定连通返回。
     */
    public CloudAsrClient.TestResult test(String apiKey, String endpoint) {
        long start = System.currentTimeMillis();
        Path silence = null;
        try {
            Credentials cred = parseKey(apiKey);
            silence = Files.createTempFile("volc_asr_test_", ".pcm");
            Files.write(silence, new byte[16_000]); // 0.5s × 32000B/s ÷ 2（全零即静音）
            String url = endpoint == null || endpoint.isBlank() ? DEFAULT_ENDPOINT : endpoint.trim();
            transcribe(silence, apiKey, url, true, true, false, null);
            return new CloudAsrClient.TestResult(true, System.currentTimeMillis() - start, "连接成功（豆包语音识别可达）");
        } catch (BizException e) {
            return new CloudAsrClient.TestResult(false, System.currentTimeMillis() - start, e.getMessage());
        } catch (Exception e) { /* 失败已通过 TestResult 返回错误信息 */
            return new CloudAsrClient.TestResult(false, System.currentTimeMillis() - start, rootMessage(e));
        } finally {
            if (silence != null) {
                try {
                    Files.deleteIfExists(silence);
                } catch (IOException ignored) {
                }
            }
        }
    }

    /** 段级重试：服务端偶发 remote error（1204）等瞬时故障；鉴权失败不重试直接抛；测试模式失败也不重试（测试即验证，重试无意义） */
    private List<Cue> recognizeWithRetry(Path seg, Credentials cred, String url, String format,
                                         double offset, java.util.concurrent.atomic.AtomicInteger framesSeen,
                                         boolean diarize, boolean testMode) {
        BizException last = null;
        List<Cue> segCues = new ArrayList<>();
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                segCues.addAll(recognizeSegment(seg, cred, url, format, offset, framesSeen, testMode, diarize));
                return segCues;
            } catch (BizException e) {
                last = e;
                String msg = String.valueOf(e.getMessage());
                if (!RetrySupport.hasMoreAttempts(attempt, 3) || testMode || msg.contains("401") || msg.contains("403")) {
                    throw e;
                }
                log.warn("豆包识别分段失败（第 {} 次尝试）: {}", attempt, e.getMessage());
                try {
                    Thread.sleep(RetrySupport.linearDelayMs(attempt, 2000L));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            } catch (Exception e) {
                // 网络 IO 等非服务端错误：与原串行语义一致，不重试直接失败
                throw new BizException("豆包语音识别失败: " + rootMessage(e));
            }
        }
        throw last;
    }

    /** 转写分段：音频文件 + 全局起始秒（秒，cue 时间 = 段内毫秒/1000 + start）。 */
    private record Segment(Path file, double start) {
    }

    /**
     * 切段（单遍 ffmpeg）：统一转 16k mono 16bit 裸 PCM（无容器头，分片天然对齐；wav/mp3/m4a 容器在
     * 服务端分片重组时均报解码失败）。段长自适应——段数恰好铺满一波并行连接（waves×SEGMENT_PARALLELISM
     * 个），消除「一波只有两三段在跑」的浪位；>60min 音频按整波规划段长，240s 下限保证 30s 重叠
     * 占比 ≤12.5%。相邻段一律加 30s 重叠：段 i 从 i*segSeconds-30 开始，重叠区=上一段末尾 30s 的
     * 裸 PCM 字节直接拼接（零解码）——说话人分离时给跨段并查集提供等价关系，普通转写让跨界
     * utterance 在相邻段保持完整后时序去重。
     */
    private List<Segment> toAudioSegments(Path audio, Path workDir)
            throws IOException, InterruptedException {
        double duration = probeDurationSeconds(audio);
        long waves = Math.max(1, (long) Math.ceil(duration / ((double) SEGMENT_SECONDS * SEGMENT_PARALLELISM)));
        int segSeconds = (int) Math.min(SEGMENT_SECONDS, Math.max(MIN_SEGMENT_SECONDS,
                Math.ceil(duration / (waves * (double) SEGMENT_PARALLELISM))));
        Process p = new ProcessBuilder(
                props.getFfmpegBin(), "-y", "-hide_banner", "-loglevel", "error",
                "-i", audio.toString(),
                "-vn", "-ac", "1", "-ar", "16000", "-c:a", "pcm_s16le",
                "-f", "segment", "-segment_time", String.valueOf(segSeconds),
                "-segment_format", "s16le",
                workDir.resolve("seg_%04d.pcm").toString()).start();
        StringBuilder err = new StringBuilder();
        Thread t = new Thread(() -> {
            try (var in = p.getErrorStream()) {
                err.append(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
        });
        t.setDaemon(true);
        t.start();
        if (!p.waitFor(30, TimeUnit.MINUTES)) {
            p.destroyForcibly();
            throw new BizException("音频分段超时");
        }
        if (p.exitValue() != 0) {
            throw new BizException("音频分段失败: " + err);
        }
        List<Path> base;
        try (var list = Files.list(workDir)) {
            base = list.filter(f -> f.getFileName().toString().startsWith("seg_")).sorted().toList();
            if (base.isEmpty()) {
                throw new BizException("音频分段失败");
            }
        }
        if (base.size() > MAX_SEGMENTS) {
            throw new BizException("音频过长（切出 " + base.size() + " 段），超出处理上限");
        }
        // 组装重叠段：seg_0 原样；seg_i = 上一段末尾 30s 字节 ++ 本段字节（裸 PCM 字节拼接，零解码）
        List<Segment> segs = new ArrayList<>(base.size());
        segs.add(new Segment(base.get(0), 0));
        for (int i = 1; i < base.size(); i++) {
            Path prev = base.get(i - 1);
            Path cur = base.get(i);
            Path out = workDir.resolve(String.format("ovl_%04d.pcm", i));
            try (var dst = Files.newByteChannel(out, java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
                try (var src = java.nio.channels.FileChannel.open(prev, java.nio.file.StandardOpenOption.READ)) {
                    long tail = Math.min((long) (SEG_OVERLAP_SECONDS * PCM_BYTES_PER_SECOND), src.size());
                    src.transferTo(src.size() - tail, tail, dst);
                }
                try (var src = java.nio.channels.FileChannel.open(cur, java.nio.file.StandardOpenOption.READ)) {
                    src.transferTo(0, src.size(), dst);
                }
            }
            segs.add(new Segment(out, i * (double) segSeconds - SEG_OVERLAP_SECONDS));
        }
        return segs;
    }

    /** 探测音频时长（解析 ffmpeg -i 的 Duration 行，秒），段长规划用 */
    private double probeDurationSeconds(Path audio) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(props.getFfmpegBin(), "-hide_banner", "-i", audio.toString()).start();
        String err;
        try (var in = p.getErrorStream()) {
            err = new String(in.readAllBytes(), StandardCharsets.UTF_8);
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

    /** 稀疏键并查集：键为 seg*1000+段内说话人编号（cue 聚类复用） */
    private static final class Dsu {
        private final java.util.HashMap<Integer, Integer> parent = new java.util.HashMap<>();

        int find(int x) {
            Integer p = parent.get(x);
            if (p == null) {
                parent.put(x, x);
                return x;
            }
            int root = x;
            while (root != parent.get(root)) {
                root = parent.get(root);
            }
            while (parent.get(x) != root) {
                int next = parent.get(x);
                parent.put(x, root);
                x = next;
            }
            return root;
        }

        void union(int a, int b) {
            int ra = find(a);
            int rb = find(b);
            if (ra != rb) {
                parent.put(ra, rb);
            }
        }
    }

    /** 碎簇归并 + 编号重排逻辑抽至 SpeakerMerge（FunASR 声纹链路共用） */

    /**
     * 段结果合并（所有豆包转写共用，说话人分离与否皆然）：相邻段重叠区去重 + 跨段说话人并查集
     * 归一（diarize 时）+ 按首次出现重排全局编号。
     * 重叠区里两段对同一 utterance 各有一份拷贝——先按「时间重叠>50% 的配对」识别（段边界硬切的
     * 残句文本对不上，必须按时间对齐），cue 级并查集聚类后每簇只保留最完整（最长）的一份、
     * 同簇并列取靠前段；每对配对同时把两份拷贝的段内说话人编号并成一个等价类（无说话人信息时
     * 跳过 union，纯做去重）。
     * 从未出现在任何重叠区的说话人无法对齐，会作为独立编号出现（已知局限，30s 重叠下罕见）。
     */
    private List<Cue> mergeDiarized(List<List<Cue>> perSeg) {
        // 先滤掉纯填充词长串（海浪/哼唱等非语音被转成的「hmm×N」行）：不参与去重配对，
        // 也避免其说话人编号污染簇规模统计（实测海浪串会被贴到真说话人身上）
        perSeg.replaceAll(FillerFilter::dropRuns);
        record Tagged(Cue c, int seg) {
        }
        List<Tagged> all = new ArrayList<>();
        for (int i = 0; i < perSeg.size(); i++) {
            for (Cue c : perSeg.get(i)) {
                all.add(new Tagged(c, i));
            }
        }
        all.sort(Comparator.comparingDouble((Tagged t) -> t.c().s()).thenComparingInt(t -> t.seg()));
        // ① 重叠区配对：cue 级并查集聚类同一 utterance 的多份拷贝；说话人编号跨段并类
        java.util.IdentityHashMap<Cue, Integer> cueNode = new java.util.IdentityHashMap<>();
        java.util.concurrent.atomic.AtomicInteger nodeSeq = new java.util.concurrent.atomic.AtomicInteger();
        Dsu cueDsu = new Dsu();
        Dsu spkDsu = new Dsu();
        for (int seg = 1; seg < perSeg.size(); seg++) {
            double cut = (double) seg * SEGMENT_SECONDS; // 本段与上一段的切分点
            // 本边界的说话人映射候选：同一 utterance 的两份拷贝给出 seg 局部类 → 上一段局部类
            List<int[]> spkPairs = new ArrayList<>(); // [seg*1000+spkA, (seg-1)*1000+spkB]
            for (int ia = 0; ia < all.size(); ia++) {
                Tagged ta = all.get(ia);
                if (ta.seg() != seg || ta.c().s() > cut + 0.3) {
                    continue; // 切分点之后才开始的不可能是重叠拷贝（0.3s 容忍 ASR 计时抖动）
                }
                Cue a = ta.c();
                int ibBest = -1;
                double bestOv = 0;
                for (int ib = 0; ib < all.size(); ib++) {
                    Tagged tb = all.get(ib);
                    if (tb.seg() != seg - 1 || tb.c().s() >= cut) {
                        continue;
                    }
                    double ov = Math.min(a.e(), tb.c().e()) - Math.max(a.s(), tb.c().s());
                    if (ov > bestOv) {
                        bestOv = ov;
                        ibBest = ib;
                    }
                }
                if (ibBest < 0 || bestOv <= 0.5 * Math.min(a.e() - a.s(), all.get(ibBest).c().e() - all.get(ibBest).c().s())) {
                    continue;
                }
                Cue best = all.get(ibBest).c();
                cueDsu.union(cueNode.computeIfAbsent(a, k -> nodeSeq.getAndIncrement()),
                        cueNode.computeIfAbsent(best, k -> nodeSeq.getAndIncrement()));
                if (a.spk() != null && best.spk() != null) {
                    spkPairs.add(new int[]{seg * 1000 + a.spk(), (seg - 1) * 1000 + best.spk()});
                }
            }
            // 投票制跨段归一（2026-11-09）：同一局部类只归到唯一目标类（配对数最多者），矛盾映射丢弃。
            // 原逐对 union 下，重叠区里一次错误配对（碎句时间重叠把两个声音连起来）就会把两个真实
            // 说话人在全局并成一类——整段视频只剩一个徽标（31min 对谈实测两次必现）。
            // 按源类投票后每边界「源类→目标类」一对一，目标类之间不会被本边界合并，塌缩无从发生；
            // 干净数据下多数票=全部配对，行为与原版一致。
            java.util.Map<Integer, java.util.Map<Integer, Integer>> votes = new java.util.HashMap<>();
            for (int[] p : spkPairs) {
                votes.computeIfAbsent(p[0], k -> new java.util.HashMap<>()).merge(p[1], 1, Integer::sum);
            }
            for (var ve : votes.entrySet()) {
                int bestTarget = 0, bestN = 0;
                for (var te : ve.getValue().entrySet()) {
                    if (te.getValue() > bestN) {
                        bestN = te.getValue();
                        bestTarget = te.getKey();
                    }
                }
                final int chosen = bestTarget;
                for (int[] p : spkPairs) {
                    if (p[0] == ve.getKey() && p[1] == chosen) {
                        spkDsu.union(p[0], p[1]);
                    }
                }
                if (ve.getValue().size() > 1) {
                    long dropped = spkPairs.stream().filter(p -> p[0] == ve.getKey() && p[1] != chosen).count();
                    log.info("跨段说话人映射冲突已丢弃: 源类{} 多数目标{}({}票)，弃 {} 票",
                            ve.getKey(), chosen, bestN, dropped);
                }
            }
        }
        // ② 每个 cue 的代表键：配过对的用并查集根，未配对的用自身下标（负数，绝不与节点根冲突）
        int n = all.size();
        int[] root = new int[n];
        for (int i = 0; i < n; i++) {
            Integer node = cueNode.get(all.get(i).c());
            root[i] = node == null ? -(i + 1) : cueDsu.find(node);
        }
        // ③ 每个拷贝簇只保留最完整（最长）的一份；同簇并列取靠前段（all 已按时间+段序排好）
        java.util.Map<Integer, Integer> keepIdx = new java.util.HashMap<>();
        for (int i = 0; i < n; i++) {
            Integer cur = keepIdx.get(root[i]);
            if (cur == null || all.get(i).c().e() - all.get(i).c().s()
                    > all.get(cur).c().e() - all.get(cur).c().s()) {
                keepIdx.put(root[i], i);
            }
        }
        // ④ 按时间序给说话人等价类重新编号（0 起，首次出现顺序）
        java.util.Map<Integer, Integer> root2Global = new java.util.HashMap<>();
        List<Cue> out = new ArrayList<>();
        int next = 0;
        for (int i = 0; i < n; i++) {
            if (keepIdx.get(root[i]) != i) {
                continue; // 该拷贝被簇内更完整的一份取代
            }
            Cue c = all.get(i).c();
            Integer spk = c.spk();
            if (spk == null) {
                out.add(c);
                continue;
            }
            int spkRoot = spkDsu.find(all.get(i).seg() * 1000 + spk);
            Integer g = root2Global.get(spkRoot);
            if (g == null) {
                g = next++;
                root2Global.put(spkRoot, g);
            }
            out.add(new Cue(c.s(), c.e(), c.t(), g));
        }
        // ⑤ 碎簇归并 + 编号重排（逻辑在 SpeakerMerge，FunASR 声纹链路共用）
        long before = out.stream().map(Cue::spk).filter(java.util.Objects::nonNull).distinct().count();
        List<Cue> merged = SpeakerMerge.dissolveFragmentClusters(out);
        long after = merged.stream().map(Cue::spk).filter(java.util.Objects::nonNull).distinct().count();
        log.info("跨段归一后说话人类数={}，碎簇归并后={}", before, after);
        log.info("豆包段结果合并: 各段共 {} 条，重叠去重后 {} 条（丢弃 {} 份拷贝）",
                n, merged.size(), n - merged.size());
        return merged;
    }

    private static String extOf(Path p) {
        String name = p.getFileName().toString().toLowerCase();
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(i + 1) : "";
    }

    // ================= 单段识别（WebSocket 事务） =================

    private List<Cue> recognizeSegment(Path wav, Credentials cred, String url, String format,
                                       double offset, java.util.concurrent.atomic.AtomicInteger framesSeen,
                                       boolean testMode, boolean diarize)
            throws Exception {
        FrameCollector collector = new FrameCollector(framesSeen, offset, diarize);
        // pcm 分片 16k mono s16le = 32000 B/s；音频时长用于核对服务端处理进度（audio_info）
        double segSeconds = format.equals("pcm") ? Files.size(wav) / 32000.0 : 0;
        long t0 = System.currentTimeMillis(); // 耗时分解：握手 / 发送完 / 首帧
        WebSocket.Builder builder = wsHttpClient.newWebSocketBuilder()
                .header("X-Api-Resource-Id", RESOURCE_ID)
                .header("X-Api-Request-Id", UUID.randomUUID().toString());
        if (cred.appKey() != null) {
            // 旧版语音控制台应用：AppID + Access Token 组合
            builder.header("X-Api-App-Key", cred.appKey())
                    .header("X-Api-Access-Key", cred.apiKey());
        } else {
            // 新版方舟 API Key：单头鉴权
            builder.header("X-Api-Key", cred.apiKey());
        }
        WebSocket ws = builder.buildAsync(URI.create(url), collector).join();
        collector.wsOpenAt = System.currentTimeMillis();

        sendFullRequest(ws, format, diarize);
        sendAudio(ws, wav);
        collector.allSent = true;
        collector.allSentAt = System.currentTimeMillis();
        // 不在此处发送 WebSocket Close：短音频按 5 倍速突发（38s 仅约 7s 发完），服务端识别处理
        // 滞后于发送，收到关闭信号会立刻把"已识别的部分"当最终结果冲出——实测 38s 音频只回前 25s，
        // 结尾整段丢失。音频结束已由最后一片的负序号声明，等定稿帧/服务端关连接/结果空闲。

        long deadline = System.currentTimeMillis()
                + (testMode ? TEST_TIMEOUT_SECONDS : TIMEOUT_SECONDS) * 1000L;
        long pollMs = testMode ? 100 : 250;
        while (!collector.done.await(pollMs, TimeUnit.MILLISECONDS)) {
            boolean timedOut = System.currentTimeMillis() > deadline;
            long idleMs = System.currentTimeMillis() - collector.lastFrameAt;
            // 收尾判定（实测 Plan 端点无定稿帧也不关连接）：
            // ① 常规：音频发完后空闲 10s 且已有结果 → 最后一帧即定稿；
            // ② 覆盖加速：audio_info 到达音频末尾 = 服务端已处理完全部音频（实测 422s 音频
            //    audio_info=422375ms 精确覆盖，含纯音乐尾奏场景——末句 end_time 做不到），
            //    不会有新内容，末帧后再缓冲 1.5s 即收尾；服务端中途吞尾时覆盖不成立，自然回退①
            // ③ 测试：收到任何服务端帧（ack/识别）即判定连通——鉴权失败走 0x0F 错误帧，
            //    ack 等中间帧=握手+鉴权已过，不必陪等服务端把静音识别出首帧（省 ~1s+）
            boolean covered = segSeconds > 0
                    && collector.lastAudioInfoMs / 1000.0 >= segSeconds - 1.0;
            boolean idleFinished = collector.allSent && (testMode ? collector.anyFrame
                    : collector.hasResult() && idleMs >= (covered ? COVERAGE_FINISH_MS : IDLE_FINISH_MS));
            if (idleFinished) {
                break;
            }
            if (!timedOut) {
                continue;
            }
            if (testMode) {
                ws.abort();
                throw new BizException("豆包连接测试超时（" + TEST_TIMEOUT_SECONDS
                        + "s 内未收到识别结果帧，收到 " + framesSeen.get() + " 帧响应）");
            }
            // 总超时兜底：优雅关闭触发服务端冲刷结果，再给 15s；仍无则放弃（段级重试接管）
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "timeout");
            } catch (Exception ignored) { /* 超时关闭 WebSocket 失败可忽略 */
            }
            if (!collector.done.await(15, TimeUnit.SECONDS)) {
                ws.abort();
                throw new BizException("豆包识别响应超时（" + TIMEOUT_SECONDS + "s，收到 "
                        + framesSeen.get() + " 帧响应）");
            }
            break;
        }
        ws.abort();
        if (collector.error != null) {
            throw new BizException(collector.error);
        }
        // 只采用最后一帧（is_last_package/负序号）的定稿结果：增量帧的切分/标点会变化，
        // 若混入会出现同句不同切分的重复文稿
        List<Cue> cues = collector.result();
        log.info("豆包单段识别完成: cues={}, frames={}, 定稿帧={}, 音频={}s, audio_info={}ms, 末句止={}s"
                        + ", 握手={}ms 发完={}ms 首帧={}ms",
                cues.size(), framesSeen.get(), collector.lastCues != null,
                String.format("%.1f", segSeconds), String.format("%.1f", collector.lastAudioInfoMs),
                String.format("%.1f", collector.lastUttEndSec),
                collector.wsOpenAt - t0, collector.allSentAt - t0,
                collector.firstFrameAt - t0);
        return cues;
    }

    private void sendFullRequest(WebSocket ws, String format, boolean diarize) {
        // 官方 demo 结构：音频元数据在 audio 字段；pcm=裸流声明完整采样参数
        String audioMeta = format.equals("pcm")
                ? "{\"format\":\"pcm\",\"codec\":\"raw\",\"rate\":16000,\"bits\":16,\"channel\":1}"
                : "{\"format\":\"" + format + "\"}";
        String req = "{\"model_name\":\"bigmodel\",\"enable_punc\":true,\"show_utterances\":true";
        if (diarize) {
            // 说话人聚类分离：需配 ssd_version=200 启动大模型 SSD；language 未指定（本项目不传 language）即满足前提
            req += ",\"enable_speaker_info\":true,\"ssd_version\":\"200\"";
        }
        req += "}";
        String json = "{\"audio\":" + audioMeta + ",\"request\":" + req + "}";
        byte[] payload = gzip(json.getBytes(StandardCharsets.UTF_8));
        // 帧结构：[4B 协议头][4B body 大端长度][body]；JSON 序列化 + gzip
        ws.sendBinary(ByteBuffer.wrap(frame(0x10, 0x11, payload)), true).join();
    }

    private void sendAudio(WebSocket ws, Path wav) throws IOException, InterruptedException {
        byte[] audio = Files.readAllBytes(wav);
        int total = (audio.length + CHUNK_SIZE - 1) / CHUNK_SIZE;
        for (int i = 0, seq = 1; i < audio.length; i += CHUNK_SIZE, seq++) {
            boolean last = i + CHUNK_SIZE >= audio.length;
            int sequence = last ? -total : seq;
            ByteBuffer seqBuf = ByteBuffer.allocate(4);
            seqBuf.putInt(sequence);
            ByteArrayOutputStream buf = new ByteArrayOutputStream(4 + CHUNK_SIZE);
            buf.write(seqBuf.array());
            buf.write(audio, i, Math.min(CHUNK_SIZE, audio.length - i));
            // audio 分片无序列化(仅 gzip)，序号含在 body 内；每片都是独立 WebSocket 消息(last=true)
            ws.sendBinary(ByteBuffer.wrap(frame(0x20, 0x01, gzip(buf.toByteArray()))), true).join();
            if (!last) {
                TimeUnit.MILLISECONDS.sleep(CHUNK_SLEEP_MS);
            }
        }
    }

    /** [0]=0x11 [1]=消息类型<<4|标志 [2]=序列化<<4|压缩 [3]=0 [4..8]=body 大端长度 [8..]=body */
    private static byte[] frame(int typeAndFlags, int serializationCompression, byte[] body) {
        byte[] out = new byte[8 + body.length];
        out[0] = 0x11;
        out[1] = (byte) typeAndFlags;
        out[2] = (byte) serializationCompression;
        out[3] = 0x00;
        out[4] = (byte) (body.length >>> 24);
        out[5] = (byte) (body.length >>> 16);
        out[6] = (byte) (body.length >>> 8);
        out[7] = (byte) body.length;
        System.arraycopy(body, 0, out, 8, body.length);
        return out;
    }

    private static byte[] gzip(byte[] data) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
                gz.write(data);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] gunzip(byte[] data) {
        try (GZIPInputStream gz = new GZIPInputStream(new java.io.ByteArrayInputStream(data))) {
            return gz.readAllBytes();
        } catch (IOException e) {
            return data;
        }
    }

    private static String snippet(String s) {
        String clean = s.replaceAll("\\s+", " ");
        return clean.length() > 200 ? clean.substring(0, 200) + "…" : clean;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
    }

    private void cleanup(Path dir) {
        try (var list = Files.list(dir)) {
            list.forEach(f -> {
                try {
                    Files.deleteIfExists(f);
                } catch (IOException ignored) {
                }
            });
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
        }
    }

    /** 收集服务端二进制帧并就地解析；只保留定稿帧（is_last_package/负序号）的识别结果 */
    private class FrameCollector implements WebSocket.Listener {

        final CountDownLatch done = new CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicInteger framesSeen;
        final double offset;
        /** 说话人分离标记：开了分离但首个含 utterance 的帧没解析到说话人编号时，打一条原始样例告警（服务端字段变更时暴露） */
        final boolean diarize;
        boolean sampleLogged;
        volatile String error;
        volatile List<Cue> lastCues;
        volatile List<Cue> latestCues;
        /** 最新帧 audio_info.duration 原始值（单位待实测确认，假设 ms；用于判断服务端已处理到哪） */
        volatile double lastAudioInfoMs;
        /** 最新帧最后一句 end_time（秒，含本段 offset 前） */
        volatile double lastUttEndSec;
        /** 音频是否已全部发出（空闲判定前置条件：发送中的正常推帧间隔不算空闲） */
        volatile boolean allSent;
        /** 全部发出时刻（耗时分解日志用） */
        volatile long allSentAt;
        /** WebSocket 握手完成时刻（耗时分解日志用） */
        volatile long wsOpenAt;
        /** 首个服务端帧到达时刻（耗时分解日志用；0=未收到） */
        volatile long firstFrameAt;
        /** 是否收到过任何服务端帧（测试模式连通判定：ack/识别帧=握手+鉴权已过） */
        volatile boolean anyFrame;
        /** 最近一帧到达时刻（空闲判定用） */
        volatile long lastFrameAt;
        // WebSocket 大消息会被拆成多个 fragment（last=false），需累积到 last=true 才是完整帧
        ByteArrayOutputStream pending;

        FrameCollector(java.util.concurrent.atomic.AtomicInteger framesSeen, double offset, boolean diarize) {
            this.framesSeen = framesSeen;
            this.offset = offset;
            this.diarize = diarize;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            if (pending == null) {
                pending = new ByteArrayOutputStream();
            }
            byte[] bytes = new byte[data.remaining()];
            data.get(bytes);
            pending.write(bytes, 0, bytes.length);
            if (!last) {
                webSocket.request(1);
                return null;
            }
            byte[] complete = pending.toByteArray();
            pending = null;
            handleFrame(complete);
            webSocket.request(1);
            return null;
        }

        private void handleFrame(byte[] bytes) {
            framesSeen.incrementAndGet();
            lastFrameAt = System.currentTimeMillis();
            if (firstFrameAt == 0) {
                firstFrameAt = lastFrameAt;
            }
            anyFrame = true;
            if (bytes.length < 8) {
                return;
            }
            int messageType = (bytes[1] >> 4) & 0x0F;
            int flags = bytes[1] & 0x0F;
            boolean gzipped = (bytes[2] & 0x0F) == 0x01;
            try {
                byte[] raw = bodyOf(bytes, flags);
                if (gzipped) {
                    raw = gunzip(raw);
                }
                if (messageType == 0x0F) {
                    error = "豆包服务返回错误: " + snippet(new String(raw, StandardCharsets.UTF_8));
                    done.countDown();
                    return;
                }
                if (messageType != 0x09) {
                    return; // server ack 等中间帧
                }
                // 响应 JSON 顶层即 {audio_info:{duration}, result:{text, utterances}}
                JsonNode root = om.readTree(raw);
                if (root.path("code").asInt(0) != 0) {
                    error = "豆包识别返回错误 code=" + root.path("code").asInt()
                            + ": " + snippet(root.path("statusMsg").asText(""));
                    done.countDown();
                    return;
                }
                List<Cue> frameCues = cuesOf(root.path("result"));
                lastAudioInfoMs = root.path("audio_info").path("duration").asDouble(lastAudioInfoMs);
                JsonNode utts = root.path("result").path("utterances");
                if (utts.isArray() && utts.size() > 0) {
                    lastUttEndSec = utts.get(utts.size() - 1).path("end_time").asLong(0) / 1000.0;
                }
                boolean isLast = root.path("is_last_package").asBoolean(false)
                        || root.path("payload_sequence").asInt(1) < 0
                        || root.path("sequence").asInt(1) < 0;
                synchronized (this) {
                    latestCues = frameCues;
                    if (isLast) {
                        lastCues = frameCues;
                    }
                }
                if (diarize && !sampleLogged && utts.isArray() && utts.size() > 0
                        && frameCues.stream().noneMatch(c -> c.spk() != null)) {
                    // 开了分离却没解析到说话人编号：打出原始字段结构供核对（服务端字段名变更时第一时间暴露）
                    sampleLogged = true;
                    log.warn("豆包说话人分离未解析到说话人编号，utterance 原始样例: {}", utts.get(0).toString());
                }
                if (isLast) {
                    done.countDown();
                }
            } catch (IOException e) {
                log.warn("豆包响应帧解析失败（跳过）: len={}, {}", bytes.length, e.getMessage());
            }
        }

        /** body 提取：实测帧布局 flags=1 时 [4B 头][4B sequence][4B size][payload]，否则无 sequence */
        private static byte[] bodyOf(byte[] frame, int flags) {
            int off = (flags & 0x01) != 0 ? 8 : 4;
            int size = ((frame[off] & 0xFF) << 24) | ((frame[off + 1] & 0xFF) << 16)
                    | ((frame[off + 2] & 0xFF) << 8) | (frame[off + 3] & 0xFF);
            int start = off + 4;
            int end = Math.min(start + size, frame.length);
            byte[] raw = new byte[Math.max(0, end - start)];
            System.arraycopy(frame, start, raw, 0, raw.length);
            return raw;
        }

        private List<Cue> cuesOf(JsonNode result) {
            List<Cue> cues = new ArrayList<>();
            for (JsonNode utt : result.path("utterances")) {
                String text = utt.path("text").asText("").trim();
                if (text.isEmpty()) {
                    continue;
                }
                double s = utt.path("start_time").asLong(0) / 1000.0 + offset;
                double e = utt.path("end_time").asLong(0) / 1000.0 + offset;
                if (e > s) {
                    cues.add(new Cue(s, e, text, speakerOf(utt)));
                }
            }
            return cues;
        }

        /**
         * utterance 的说话人编号：实测 Plan 端点（大模型录音文件识别）返回 additions.speaker_id
         * （数字字符串 "0"/"1"…）；additions.speaker（官方 HTTP 标准版文档口径）与顶层 speaker 作兜底。
         * 未开启分离或字段缺失返回 null。
         */
        private static Integer speakerOf(JsonNode utt) {
            JsonNode n = utt.path("additions").path("speaker_id");
            if (n.isMissingNode() || n.isNull()) {
                n = utt.path("additions").path("speaker");
            }
            if (n.isMissingNode() || n.isNull()) {
                n = utt.path("speaker");
            }
            if (n.isMissingNode() || n.isNull()) {
                return null;
            }
            try {
                return Integer.parseInt(n.asText().trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }

        /** 定稿帧优先；服务端未显式发定稿帧时回退最后一帧快照 */
        List<Cue> result() {
            List<Cue> c = lastCues != null ? lastCues : latestCues;
            return c == null ? List.of() : c;
        }

        boolean hasResult() {
            return lastCues != null || latestCues != null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            done.countDown();
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            this.error = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            done.countDown();
        }
    }
}
