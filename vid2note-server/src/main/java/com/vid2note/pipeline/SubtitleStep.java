package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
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
import java.util.List;

/**
 * 步骤0：平台字幕直读（B站/YouTube）。有可用字幕时下载并转为文稿产物（cues.json + subtitle.srt），
 * TranscribeStep 据此跳过 FunASR 语音转写——转写环节从分钟级降为秒级。
 * 音频下载/抽轨不受影响照常执行（播放器音轨与视频下载合流依赖本地音轨）。
 * 任一环节失败均静默回退语音转写链路（除用户取消外不抛异常、不判任务失败）。
 */
@Component
@Order(5)
public class SubtitleStep implements PipelineStep {

    private static final Logger log = LoggerFactory.getLogger(SubtitleStep.class);

    private final YtDlpClient ytDlp;
    private final BilibiliClient bilibiliClient;
    private final AppProperties props;
    private final ObjectMapper om;
    private final com.vid2note.learn.SentIdxRemapper sentIdxRemapper;

    public SubtitleStep(YtDlpClient ytDlp, BilibiliClient bilibiliClient, AppProperties props, ObjectMapper om,
                        com.vid2note.learn.SentIdxRemapper sentIdxRemapper) {
        this.ytDlp = ytDlp;
        this.bilibiliClient = bilibiliClient;
        this.props = props;
        this.om = om;
        this.sentIdxRemapper = sentIdxRemapper;
    }

    @Override
    public String name() {
        return "subtitle";
    }

    @Override
    public boolean skip(TaskContext ctx) {
        // 重新生成文稿强制语音识别；文稿已存在（重试续跑）、上传任务、非字幕支持平台（抖音）时跳过
        return ctx.forceAsr()
                || ctx.ops().hasArtifact(TaskArtifact.CUES)
                || ctx.getTask().getSourceUrl() == null
                || !(Platforms.BILIBILI.equals(ctx.getTask().getPlatform())
                || Platforms.YOUTUBE.equals(ctx.getTask().getPlatform()));
    }

    @Override
    public void run(TaskContext ctx) {
        try {
            doRun(ctx);
        } catch (TaskContext.CancelledException e) {
            throw e;
        } catch (Exception e) {
            log.warn("字幕直读失败，回退语音转写: taskId={}, {}", ctx.taskId(), e.getMessage());
        }
    }

    private void doRun(TaskContext ctx) throws IOException {
        String platform = ctx.getTask().getPlatform();
        if (Platforms.BILIBILI.equals(platform)) {
            // B 站：风控下 yt-dlp 探测必挂（v_voucher），直接走原生接口；失败同样静默回退语音转写
            doRunBilibili(ctx);
            return;
        }
        String url = ytDlp.resolveUrl(ctx.getTask().getSourceUrl());
        String proxy = Platforms.YOUTUBE.equals(platform) ? props.getYtdlpProxy() : null;
        YtDlpClient.CookieSpec cookie = YtDlpClient.buildCookieSpec(
                ctx.cookieForPlatform(platform), Path.of(ctx.getTask().getFileDir()));

        ctx.ops().status(TaskStatus.DOWNLOADING, 1, "检测平台字幕…");
        YtDlpClient.CaptionProbe probe = ytDlp.probeCaptions(url, cookie, null, proxy);
        if (probe.title() != null || probe.thumbnail() != null || probe.duration() != null) {
            ctx.ops().updateMeta(probe.title(), probe.thumbnail(), probe.duration());
        }
        if (probe.bestLang() == null) {
            ctx.ops().progress(2, "无平台字幕，将走语音转写");
            return;
        }

        ctx.checkCancelled();
        ctx.ops().progress(2, "下载平台字幕（" + probe.bestLang() + "）…");
        Path subFile = ytDlp.downloadSubtitle(url, Path.of(ctx.getTask().getFileDir()),
                probe.bestLang(), cookie, null, proxy);
        finishSubtitles(ctx, subFile, probe.bestLang());
    }

    /** B 站原生字幕链路：view + player/wbi/v2 接口探测与下载（游客可用，Cookie 透传）。
     *  语言偏好=任务 sub_lang（2026-11-16 B 站英文素材选轨修复）：null/''/zh=auto 现行为，en=无 en 轨走语音转写。 */
    private void doRunBilibili(TaskContext ctx) throws IOException {
        String url = ctx.getTask().getSourceUrl();
        String cookie = ctx.cookieForPlatform(ctx.getTask().getPlatform());
        String bias = "en".equalsIgnoreCase(ctx.getTask().getSubLang()) ? "en" : null;

        ctx.ops().status(TaskStatus.DOWNLOADING, 1, "检测平台字幕…");
        YtDlpClient.CaptionProbe probe;
        try {
            probe = bilibiliClient.probeCaptions(url, cookie, bias);
        } catch (Exception e) { log.debug("平台字幕检测失败，改走语音转写: {}", e.getClass().getSimpleName());
            ctx.ops().progress(2, "平台字幕检测失败，将走语音转写");
            return;
        }
        if (probe.title() != null || probe.thumbnail() != null || probe.duration() != null) {
            ctx.ops().updateMeta(probe.title(), probe.thumbnail(), probe.duration());
        }
        if (probe.bestLang() == null) {
            // en 偏好下无 en 轨也走这里：绝不用 zh 轨当英文原文
            ctx.ops().progress(2, bias == null ? "无平台字幕，将走语音转写" : "无英文字幕轨（偏好 en），将走语音转写");
            log.info("B站无可用字幕轨，走语音转写: taskId={}, bias={}", ctx.taskId(), bias == null ? "auto" : bias);
            return;
        }

        ctx.checkCancelled();
        ctx.ops().progress(2, "下载平台字幕（" + probe.bestLang() + "）…");
        Path subFile = bilibiliClient.downloadSubtitle(url, Path.of(ctx.getTask().getFileDir()),
                probe.bestLang(), cookie);
        finishSubtitles(ctx, subFile, probe.bestLang());
    }

    /** 字幕产物落盘（两条链路共用）；字幕缺失/下载失败/内容为空时静默回退语音转写 */
    private void finishSubtitles(TaskContext ctx, Path subFile, String lang) throws IOException {
        if (subFile == null) {
            ctx.ops().progress(2, "字幕下载失败，将走语音转写");
            return;
        }

        List<Cue> cues = TranscribeStep.normalize(SubtitleParser.parse(subFile));
        if (cues.isEmpty()) {
            ctx.ops().progress(2, "字幕内容为空，将走语音转写");
            return;
        }
        // 文稿标点优先（2026-12-09，设置→视频与字幕，默认关）：平台字幕本身可能完全不产标点——
        // B站 ai-zh 字幕轨实测 0 标点（同一视频 ai-en 74 个 / ai-ja 680 个），直读会让文稿变成无句读长串。
        // 开启后遇到这类字幕不落盘、静默回退语音识别（ASR 自带标点，实测百炼 qwen-audio 45s 音频 128 词 35 处标点）。
        if (ctx.punctPreferAsr() && !hasPunctuation(cues)) {
            log.info("平台字幕无标点，按「文稿标点优先」改走语音识别: taskId={}, lang={}, cues={}",
                    ctx.taskId(), lang, cues.size());
            ctx.ops().progress(2, "平台字幕无标点，改走语音识别…");
            Files.deleteIfExists(subFile);
            return;
        }

        Path dir = Path.of(ctx.getTask().getFileDir());
        Path cuesPath = dir.resolve("cues.json");
        List<Cue> oldCues = null;
        try {
            if (Files.exists(cuesPath)) {
                oldCues = om.readValue(cuesPath.toFile(), new com.fasterxml.jackson.core.type.TypeReference<List<Cue>>() {
                });
            }
        } catch (Exception ignore) {
            // 旧文稿读不出则跳过重映射
        }
        try {
            com.vid2note.common.util.AtomicFiles.writeString(cuesPath, om.writeValueAsString(cues));
            com.vid2note.common.util.AtomicFiles.writeString(dir.resolve("subtitle.srt"), SrtUtil.toSrt(cues));
        } catch (IOException e) {
            throw new IllegalStateException("字幕产物写入失败", e);
        }
        Files.deleteIfExists(subFile);
        ctx.ops().addArtifact(TaskArtifact.CUES, dir.resolve("cues.json").toString());
        ctx.ops().addArtifact(TaskArtifact.SRT, dir.resolve("subtitle.srt").toString());
        sentIdxRemapper.remap(ctx.getTask().getUserId(), ctx.taskId(), oldCues, cues);
        ctx.ops().progress(2, "已使用平台字幕（" + lang + "），跳过语音识别");
        log.info("字幕直读完成: taskId={}, lang={}, cues={}", ctx.taskId(), lang, cues.size());
    }

    /**
     * 字幕是否带句读（「文稿标点优先」判据，2026-12-09）：句末标点占比 ≥ {@link #PUNCT_RATIO} 即认为有标点。
     *
     * <p>阈值沿用已下线补标点功能的触发口径（&lt;5% 视为「引擎不产标点」），实测可分：
     * B站 ai-zh 字幕轨 0%（839 行全无标点，抽查 5 个视频一致），本地 FunASR / 火山 ASR / 抖音 / 小红书
     * 文稿接近 100%；英文/日文字幕轨也有句读。分界清楚，不需要模糊判断。
     *
     * <p>只看句末标点（。！？.!?…），不要求逗号——有些人工字幕只用句号断句也算合格；
     * 纯英文句末缩略点（"Dr."）不影响比例量级。
     */
    static boolean hasPunctuation(List<Cue> cues) {
        int total = 0;
        int withTerminal = 0;
        for (Cue c : cues) {
            if (c == null || c.t() == null || c.t().isBlank()) {
                continue;
            }
            total++;
            if (SENTENCE_END.matcher(c.t()).find()) {
                withTerminal++;
            }
        }
        return total == 0 || (double) withTerminal / total >= PUNCT_RATIO;
    }

    /** 句末标点（判定「这条字幕带句读」） */
    private static final java.util.regex.Pattern SENTENCE_END =
            java.util.regex.Pattern.compile("[。！？.!?…]");
    /** 句末标点覆盖率下限：≥5% 视为字幕本身带标点（与已下线补标点功能的触发阈值同口径） */
    private static final double PUNCT_RATIO = 0.05;
}
