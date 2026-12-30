package com.vid2note.asr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.RetrySupport;
import com.vid2note.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/**
 * 阿里云百炼语音识别（qwen-audio-3.1-asr-flash 原生协议，2026-12-04）。
 *
 * <p>百炼的语音模型<b>不走</b> OpenAI Whisper 的 {@code POST /audio/transcriptions}（该路径 404），
 * 只提供原生 {@code POST /api/v1/services/aigc/multimodal-generation/generation}：
 * {@code input.messages[].content=[{type:input_audio,input_audio:{data:"data:audio/mpeg;base64,..."}}]}，
 * 单次限制 5 分钟 / 10MB（Base64 后）。因此长音频由本类用 ffmpeg 切片（270s + 10s 重叠）并行识别，
 * 时间轴按片起点毫秒偏移拼接，重叠区按「时间重叠 >50% 且文本包含」去重。
 *
 * <p>返回结构：{@code sentence.words[]}（每词 begin_time/end_time 毫秒 + punctuation），
 * 按句末标点/长停顿/时长上限聚成 Cue；{@code text} 是整段全文，不用于切句。
 * 兼容模式 {@code /compatible-mode/v1/chat/completions} 不返回时间戳，故不使用。
 *
 * <p>分段策略：<b>精确分段不重叠</b>（名义 270s 一刀，切点就近吸附到静音中点，避免切在词中间）。曾试过 10s 重叠 + 文本去重，实测同一段语音在
 * 前后片会给出不同字（"慢慢地" vs "慢慢的"），包含式去重失效 → 边界重复句；精确分段天然无重复，
 * 跨段断句由 {@code TranscribeStep.normalize} 的碎片合并收口（宽度 ≤24 且无句末标点即并回）。
 */
@Service
public class BailianAsrClient {

    private static final Logger log = LoggerFactory.getLogger(BailianAsrClient.class);

    public static final String DEFAULT_MODEL = "qwen-audio-3.1-asr-flash";
    /** 官方同步接口路径（相对工作空间域名/公网 dashscope 域名） */
    private static final String NATIVE_PATH = "/api/v1/services/aigc/multimodal-generation/generation";
    /** 单次请求音频上限 5min；名义片长 270s，切点可在 ±20s 内吸附到静音（最长片 290s < 5min） */
    private static final int CHUNK_SECONDS = 270;
    /** 静音吸附窗口（秒）：切点最多偏离名义边界这么远，保证单片不超 5 分钟 */
    private static final double CUT_WINDOW_SECONDS = 20;
    /** silencedetect 参数：低于 -35dB 且持续 0.35s 视为静音 */
    private static final String SILENCE_FILTER = "silencedetect=noise=-35dB:d=0.35";
    private static final int PARALLELISM = 3;
    private static final int MAX_SEGMENTS = 200;
    /** Base64 后 ≤10MB（10MB × 3/4 约 7.5MB） */
    private static final long MAX_AUDIO_BYTES = 7_000_000L;
    /** 连通性探测用的公网样例音频（官方文档示例，约 2 秒中文语音） */
    private static final String PROBE_AUDIO_URL =
            "https://dashscope.oss-cn-beijing.aliyuncs.com/audios/welcome.mp3";
    private static final Set<String> TERMINAL_PUNCTS =
            Set.of("。", "！", "？", "；", "…", "!", "?", ";", ".", "．");

    private final RestClient client;
    private final AppProperties props;
    private final ObjectMapper om;

    public BailianAsrClient(@Qualifier("cloudAsrRestClient") RestClient client, AppProperties props, ObjectMapper om) {
        this.client = client;
        this.props = props;
        this.om = om;
    }

    record Segment(int index, double start, Path file) {
    }

    record Word(double beginMs, double endMs, String text, String punctuation) {
    }

    // ---------------- 转写主入口 ----------------

    /** 转写；任何失败抛 BizException（由 TranscribeStep 回退本地 FunASR）。progress(done,total) 为分片进度 */
    public Transcript transcribe(Path audio, String baseUrl, String apiKey, String model,
                                 BiConsumer<Integer, Integer> progress) {
        String host = nativeHost(baseUrl);
        String m = model == null || model.isBlank() ? DEFAULT_MODEL : model.trim();
        Path workDir = null;
        try {
            double duration = probeDuration(audio);
            workDir = Files.createTempDirectory("bailian_asr_");
            List<Segment> segments = slice(audio, duration, workDir);
            List<List<Word>> perSeg = recognizeAll(host, apiKey, m, segments, progress);
            List<Cue> cues = mergeCues(segments, perSeg);
            if (cues.isEmpty()) {
                throw new BizException("云端识别返回为空");
            }
            log.info("百炼语音识别完成: model={}, 音频 {}s / {} 片, cues={}", m, Math.round(duration),
                    segments.size(), cues.size());
            return new Transcript(duration, cues);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("百炼识别调用失败: " + rootMessage(e));
        } finally {
            cleanup(workDir);
        }
    }

    /** 连通性测试：拿官方公网样例真实转写一次（只 GET /models 会假绿，见需求池 #37/#62） */
    public CloudAsrClient.TestResult test(String baseUrl, String apiKey, String model) {
        long start = System.currentTimeMillis();
        try {
            String host = nativeHost(baseUrl);
            String m = model == null || model.isBlank() ? DEFAULT_MODEL : model.trim();
            JsonNode words = request(host, apiKey, m, PROBE_AUDIO_URL);
            if (words == null || words.isEmpty()) {
                return new CloudAsrClient.TestResult(false, System.currentTimeMillis() - start,
                        "接口可达但探测音频未返回识别结果，请检查模型名是否正确");
            }
            return new CloudAsrClient.TestResult(true, System.currentTimeMillis() - start,
                    "连通正常（真实转写探测通过，识别 " + words.size() + " 个词）");
        } catch (RestClientResponseException e) {
            return new CloudAsrClient.TestResult(false, System.currentTimeMillis() - start,
                    "HTTP " + e.getStatusCode().value() + ": "
                            + httpMessage(e.getStatusCode().value(), e.getResponseBodyAsString()));
        } catch (Exception e) { /* 失败已通过 TestResult 返回错误信息 */
            return new CloudAsrClient.TestResult(false, System.currentTimeMillis() - start, rootMessage(e));
        }
    }

    // ---------------- 分片识别 ----------------

    private List<List<Word>> recognizeAll(String host, String apiKey, String model, List<Segment> segments,
                                          BiConsumer<Integer, Integer> progress)
            throws InterruptedException, ExecutionException {
        List<List<Word>> out = new ArrayList<>(segments.size());
        for (int i = 0; i < segments.size(); i++) {
            out.add(List.of());
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(PARALLELISM, segments.size()));
        AtomicInteger done = new AtomicInteger();
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Segment seg : segments) {
                futures.add(pool.submit(() -> {
                    List<Word> words = recognizeWithRetry(host, apiKey, model, seg.file());
                    out.set(seg.index(), words);
                    int d = done.incrementAndGet();
                    if (progress != null) {
                        progress.accept(d, segments.size());
                    }
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        return out;
    }

    private List<Word> recognizeWithRetry(String host, String apiKey, String model, Path file) {
        RuntimeException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                JsonNode words = request(host, apiKey, model, "data:audio/mpeg;base64," + base64(file));
                return parseWords(words);
            } catch (RestClientResponseException e) {
                String body = e.getResponseBodyAsString();
                // 长静音片：服务端 400 ASR_RESPONSE_HAVE_NO_WORDS，视为空片而非失败
                if (body != null && body.contains("ASR_RESPONSE_HAVE_NO_WORDS")) {
                    return List.of();
                }
                if (e.getStatusCode().is5xxServerError() || e.getStatusCode().value() == 429) {
                    last = e;
                    sleep(RetrySupport.linearDelayMs(attempt + 1, 1200L));
                    continue;
                }
                throw new BizException("百炼识别失败(HTTP " + e.getStatusCode().value() + "): "
                        + httpMessage(e.getStatusCode().value(), body));
            } catch (BizException e) {
                throw e;
            } catch (Exception e) { /* 记录异常并在外层重试 */
                last = new BizException("百炼识别调用失败: " + rootMessage(e));
                sleep(RetrySupport.linearDelayMs(attempt + 1, 800L));
            }
        }
        throw last == null ? new BizException("百炼识别失败") : last;
    }

    /** 发一次原生接口请求，返回响应 JSON 的根节点（成功时） */
    private JsonNode request(String host, String apiKey, String model, String audioData) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("type", "input_audio");
        content.put("input_audio", Map.of("data", audioData));
        Map<String, Object> message = Map.of("role", "user", "content", List.of(content));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("input", Map.of("messages", List.of(message)));
        body.put("parameters", Map.of("format", "mp3", "sample_rate", "16000"));

        String json;
        try {
            json = om.writeValueAsString(body);
        } catch (Exception e) {
            throw new BizException("请求体序列化失败: " + rootMessage(e));
        }
        String raw = client.post()
                .uri(host + NATIVE_PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(h -> {
                    if (apiKey != null && !apiKey.isBlank()) {
                        h.setBearerAuth(apiKey.trim());
                    }
                })
                .body(json)
                .retrieve()
                .body(String.class);
        try {
            JsonNode root = om.readTree(raw == null ? "{}" : raw);
            if (root.hasNonNull("code") && !"0".equals(root.path("code").asText())) {
                throw new BizException("百炼识别失败: " + root.path("code").asText() + " "
                        + root.path("message").asText(""));
            }
            return root;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("百炼响应解析失败: " + rootMessage(e));
        }
    }

    private static List<Word> parseWords(JsonNode root) {
        JsonNode sentence = root.path("sentence");
        if (!sentence.isObject()) {
            sentence = root.path("output").path("sentence");
        }
        JsonNode arr = sentence.path("words");
        if (!arr.isArray()) {
            return List.of();
        }
        List<Word> words = new ArrayList<>(arr.size());
        for (JsonNode w : arr) {
            String text = w.path("text").asText("");
            String punct = w.path("punctuation").asText("");
            // 注意：英文的空格是独立 word（text=" "），必须保留，否则 "under" + "a" 会粘成 "undera"
            if (text.isEmpty() && punct.isEmpty()) {
                continue;
            }
            double begin = w.path("begin_time").asDouble(0);
            double end = Math.max(w.path("end_time").asDouble(begin), begin);
            words.add(new Word(begin, end, text, punct));
        }
        return words;
    }

    // ---------------- 时间轴拼接 ----------------

    /** 按片起点偏移 + 句末标点/停顿聚句（片间不重叠，不存在重复语音） */
    static List<Cue> mergeCues(List<Segment> segments, List<List<Word>> perSeg) {
        List<Cue> acc = new ArrayList<>();
        for (int i = 0; i < segments.size(); i++) {
            acc.addAll(cuesOf(perSeg.get(i), segments.get(i).start()));
        }
        acc.sort((a, b) -> Double.compare(a.s(), b.s()));
        // 兜底：剔除空文本/倒挂时间，保证下游 cue 合法
        acc.removeIf(c -> c.t() == null || c.t().isBlank() || c.e() < c.s());
        return acc;
    }

    static List<Cue> cuesOf(List<Word> words, double offsetSec) {
        List<Cue> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        double start = -1;
        double end = -1;
        double prevEnd = -1;
        for (Word w : words) {
            String text = w.text() == null ? "" : w.text();
            String punct = w.punctuation() == null ? "" : w.punctuation();
            if (text.isEmpty() && punct.isEmpty()) {
                continue; // 空格 word 是英文分隔符，不能丢
            }
            double ws = w.beginMs() / 1000.0 + offsetSec;
            double we = Math.max(w.endMs() / 1000.0 + offsetSec, ws);
            boolean pause = prevEnd >= 0 && ws - prevEnd > 1.5;
            boolean tooLong = start >= 0 && (we - start > 20 || sb.length() > 80);
            if (sb.length() > 0 && (pause || tooLong)) {
                out.add(new Cue(start, Math.max(end, prevEnd), txt(sb)));
                sb.setLength(0);
            }
            if (sb.length() == 0) {
                start = ws;
            }
            sb.append(text);
            if (!punct.isBlank()) {
                sb.append(punct);
            }
            end = we;
            prevEnd = we;
            if (!punct.isBlank() && TERMINAL_PUNCTS.contains(punct.trim())) {
                out.add(new Cue(start, end, txt(sb)));
                sb.setLength(0);
                start = -1;
            }
        }
        if (sb.length() > 0) {
            out.add(new Cue(start, Math.max(end, start), txt(sb)));
        }
        return out;
    }

    /** 英文空格 word 会带来连续空格（"Just" + " " + " give"），统一折叠为单空格 */
    private static String txt(StringBuilder sb) {
        return sb.toString().replaceAll("\s+", " ").trim();
    }

    // ---------------- 音频切片 ----------------

    private List<Segment> slice(Path audio, double duration, Path workDir) throws IOException, InterruptedException {
        int count = Math.max(1, (int) Math.ceil(duration / CHUNK_SECONDS));
        if (count > MAX_SEGMENTS) {
            throw new BizException("音频过长（" + Math.round(duration / 60) + " 分钟），单任务上限 "
                    + (MAX_SEGMENTS * CHUNK_SECONDS / 60) + " 分钟");
        }
        // 切点吸附到静音中点：避免切在词中间导致前后片各带半个词（实测 270s 硬切会出现「理论理论」）
        List<double[]> silences;
        try {
            silences = detectSilences(audio);
        } catch (Exception e) {
            log.warn("静音检测失败，退回等长切片: {}", rootMessage(e));
            silences = List.of();
        }
        List<Double> bounds = chooseCuts(duration, count, silences);

        List<Segment> out = new ArrayList<>(bounds.size() - 1);
        for (int i = 0; i + 1 < bounds.size(); i++) {
            double start = bounds.get(i);
            double len = bounds.get(i + 1) - start;
            if (len <= 0.5) {
                continue;
            }
            Path file = workDir.resolve("seg_" + i + ".mp3");
            Process p = new ProcessBuilder(
                    props.getFfmpegBin(), "-y", "-hide_banner", "-loglevel", "error",
                    "-ss", String.valueOf(start),
                    "-t", String.valueOf(len),
                    "-i", audio.toString(),
                    "-vn", "-ac", "1", "-ar", "16000", "-c:a", "libmp3lame", "-b:a", "32k",
                    file.toString()).redirectErrorStream(true).start();
            if (!p.waitFor(10, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                throw new BizException("音频切片超时");
            }
            if (p.exitValue() != 0 || !Files.isRegularFile(file)) {
                throw new BizException("音频切片失败（ffmpeg 退出码 " + p.exitValue() + "）");
            }
            if (Files.size(file) > MAX_AUDIO_BYTES) {
                throw new BizException("音频切片过大（超过百炼 10MB 限制）");
            }
            out.add(new Segment(i, start, file));
        }
        return out;
    }

    /**
     * 切点：边界 0 与 duration 固定，中间每个名义边界（i×270s）在 ±{@link #CUT_WINDOW_SECONDS} 内
     * 找最优静音中点——偏离越小、静音越长越优；找不到静音就用名义边界。
     * 保证严格递增且每片 ≤ 270+20=290s（低于接口 5min 上限）。
     */
    static List<Double> chooseCuts(double duration, int count, List<double[]> silences) {
        List<Double> bounds = new ArrayList<>();
        bounds.add(0.0);
        for (int i = 1; i < count; i++) {
            double nominal = (double) i * CHUNK_SECONDS;
            double prev = bounds.get(bounds.size() - 1);
            double best = nominal;
            double bestScore = Double.MAX_VALUE;
            for (double[] s : silences) {
                double mid = (s[0] + s[1]) / 2;
                if (mid < nominal - CUT_WINDOW_SECONDS || mid > nominal + CUT_WINDOW_SECONDS) {
                    continue;
                }
                if (mid <= prev + 1 || mid >= duration - 1) {
                    continue; // 不能越过上一刀/结尾，避免空片
                }
                double score = Math.abs(mid - nominal) - Math.min(s[1] - s[0], 2.0) * 5;
                if (score < bestScore) {
                    bestScore = score;
                    best = mid;
                }
            }
            if (best <= prev + 1 || best >= duration - 1) {
                best = Math.max(prev + 1, Math.min(nominal, duration - 1));
            }
            bounds.add(best);
        }
        bounds.add(duration);
        return bounds;
    }

    /** ffmpeg silencedetect 一遍，解析 [silence_start, silence_end]（秒） */
    private List<double[]> detectSilences(Path audio) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(props.getFfmpegBin(), "-hide_banner", "-nostats",
                "-i", audio.toString(), "-af", SILENCE_FILTER, "-f", "null", "-")
                .redirectErrorStream(true).start();
        String out;
        try (var in = p.getInputStream()) {
            out = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (!p.waitFor(10, TimeUnit.MINUTES)) {
            p.destroyForcibly();
            throw new BizException("静音检测超时");
        }
        List<double[]> list = new ArrayList<>();
        Double start = null;
        for (String line : out.split("\\R")) {
            int si = line.indexOf("silence_start:");
            if (si >= 0) {
                start = parseSeconds(line.substring(si + "silence_start:".length()).trim());
                continue;
            }
            int ei = line.indexOf("silence_end:");
            if (ei >= 0 && start != null) {
                Double end = parseSeconds(line.substring(ei + "silence_end:".length()).trim());
                if (end != null && end > start) {
                    list.add(new double[]{start, end});
                }
                start = null;
            }
        }
        return list;
    }

    private static Double parseSeconds(String raw) {
        int sp = raw.indexOf(' ');
        String v = sp > 0 ? raw.substring(0, sp) : raw;
        try {
            return Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private double probeDuration(Path audio) throws IOException, InterruptedException {
        String ffprobe = props.getFfmpegBin();
        int idx = ffprobe.lastIndexOf("ffmpeg");
        if (idx >= 0) {
            ffprobe = ffprobe.substring(0, idx) + "ffprobe" + ffprobe.substring(idx + 6);
        }
        Process p = new ProcessBuilder(ffprobe, "-v", "error", "-show_entries", "format=duration",
                "-of", "default=nw=1:nk=1", audio.toString()).redirectErrorStream(true).start();
        String out;
        try (var in = p.getInputStream()) {
            out = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        }
        if (!p.waitFor(30, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new BizException("读取音频时长超时");
        }
        try {
            double d = Double.parseDouble(out);
            if (d <= 0) {
                throw new NumberFormatException();
            }
            return d;
        } catch (NumberFormatException e) {
            throw new BizException("无法读取音频时长，无法切片（ffprobe 输出: " + snippet(out) + "）");
        }
    }

    // ---------------- 工具 ----------------

    /** 用户填工作空间域名（可能带 /compatible-mode/v1、/api/v1 或完整接口路径）→ 纯 host */
    static String nativeHost(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new BizException("请填写百炼工作空间域名（如 https://llm-xxxx.cn-beijing.maas.aliyuncs.com）");
        }
        String b = baseUrl.trim();
        int cut = b.indexOf("/compatible-mode");
        if (cut < 0) {
            cut = b.indexOf("/api/v1");
        }
        if (cut > 0) {
            b = b.substring(0, cut);
        }
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        return b;
    }

    private static String base64(Path file) {
        try {
            return Base64.getEncoder().encodeToString(Files.readAllBytes(file));
        } catch (IOException e) {
            throw new BizException("读取切片失败: " + rootMessage(e));
        }
    }

    /** 错误体为空时按状态码给可读文案（百炼 401 常返回空体） */
    private static String httpMessage(int status, String body) {
        String msg = snippet(errorMessage(body));
        if (!msg.isBlank()) {
            return msg;
        }
        return switch (status) {
            case 401, 403 -> "鉴权失败：API Key 无效或无权限";
            case 404 -> "接口路径不存在：Base URL 请填工作空间域名（去掉 /compatible-mode/v1）";
            case 429 -> "请求过于频繁或额度不足";
            default -> "";
        };
    }

    private static String errorMessage(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonNode n = new ObjectMapper().readTree(body);
            String code = n.path("code").asText("");
            String msg = n.path("message").asText("");
            if (!code.isBlank() || !msg.isBlank()) {
                return (code + " " + msg).trim();
            }
        } catch (Exception ignored) {
            // 非 JSON 错误体，原样返回片段
        }
        return body;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void cleanup(Path dir) {
        if (dir == null) {
            return;
        }
        try (var paths = Files.walk(dir)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private static String snippet(String s) {
        if (s == null) {
            return "";
        }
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
}
