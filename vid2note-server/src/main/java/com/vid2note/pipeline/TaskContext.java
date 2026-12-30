package com.vid2note.pipeline;

import com.vid2note.common.util.Platforms;
import com.vid2note.task.VideoTask;
import com.vid2note.user.UserSetting;

/**
 * 步骤执行上下文：任务实体、用户设置（已解密密钥/Cookie）、进度上报与产物操作。
 */
public class TaskContext {

    public interface Ops {
        boolean isCancelled();

        void status(String status, int progress, String detail);

        void progress(int progress, String detail);

        void updateMeta(String title, String coverUrl, Double duration);

        boolean hasArtifact(String type);

        String artifactPath(String type);

        void addArtifact(String type, String path);

        /** ASR 分段进度回调 URL；未配置 callback-base-url 时返回 null */
        String progressCallbackUrl();
    }

    /** 云端语音识别配置（engine：cloud=OpenAI 兼容 HTTP；volcano=火山豆包 WebSocket；bailian=百炼原生接口） */
    public record CloudAsr(String engine, String baseUrl, String apiKey, String model) {

        public boolean enabled() {
            String e = engine == null ? "" : engine;
            if ("volcano".equals(e)) {
                return apiKey != null && !apiKey.isBlank();
            }
            if ("cloud".equals(e) || "bailian".equals(e)) {
                return baseUrl != null && !baseUrl.isBlank() && model != null && !model.isBlank();
            }
            return false;
        }

        public boolean isVolcano() {
            return "volcano".equals(engine);
        }

        public boolean isBailian() {
            return "bailian".equals(engine);
        }
    }

    /** 启用中的大模型供应商配置（null 或未填全 = 未配置，总结跳过、仅生成文稿） */
    public record LlmConfig(String baseUrl, String model, String apiKey, boolean noThinking) {

        public boolean configured() {
            return baseUrl != null && !baseUrl.isBlank() && model != null && !model.isBlank();
        }
    }

    /** 用户取消时步骤抛出此异常以快速退出（不视为失败） */
    public static class CancelledException extends RuntimeException {
        public CancelledException() {
            super("任务已取消");
        }
    }

    private final VideoTask task;
    private final UserSetting setting;
    private final LlmConfig llm;
    /** 各平台用户 Cookie（key=平台名，只放已配置的非空值；未配置平台不发 Cookie，防泄漏） */
    private final java.util.Map<String, String> platformCookies;
    private final CloudAsr cloudAsr;
    private final Ops ops;
    private final java.util.concurrent.atomic.AtomicBoolean cancelFlag;
    /** 重新生成总结的一次性标志：显式请求优先于「仅生成文稿」开关 */
    private final boolean forceSummary;
    /** 重新生成文稿的一次性标志：跳过平台字幕直读，强制语音识别（换 ASR 引擎后重转场景） */
    private final boolean forceAsr;
    /** 词块标注的一次性强制标志：显式请求（重新生成 chunks / 播放器按需补标）优先于「词块标注」生成开关 */
    private final boolean forceChunks;
    /** 显式「重构」目标集合（null=非 regen 流程：新建/失败重试，步骤仍按产物缺失自动续跑） */
    private final java.util.Set<String> regenTargets;

    public TaskContext(VideoTask task, UserSetting setting, LlmConfig llm,
                       java.util.Map<String, String> platformCookies, CloudAsr cloudAsr, Ops ops,
                       java.util.concurrent.atomic.AtomicBoolean cancelFlag,
                       boolean forceSummary, boolean forceAsr, boolean forceChunks,
                       java.util.Set<String> regenTargets) {
        this.task = task;
        this.setting = setting;
        this.llm = llm;
        this.platformCookies = platformCookies == null ? java.util.Map.of() : platformCookies;
        this.cloudAsr = cloudAsr;
        this.ops = ops;
        this.cancelFlag = cancelFlag;
        this.forceSummary = forceSummary;
        this.forceAsr = forceAsr;
        this.forceChunks = forceChunks;
        this.regenTargets = regenTargets;
    }

    public void checkCancelled() {
        if ((cancelFlag != null && cancelFlag.get()) || ops.isCancelled()) {
            throw new CancelledException();
        }
    }

    /** 取消标志视图：供长时阻塞环节（如子进程下载）在 IO 循环里轮询，删除/取消任务时快速退出 */
    public java.util.concurrent.atomic.AtomicBoolean cancelFlag() {
        return cancelFlag;
    }

    public VideoTask getTask() {
        return task;
    }

    public long taskId() {
        return task.getId();
    }

    public UserSetting getSetting() {
        return setting;
    }

    /** 启用中的大模型供应商配置（null=未配置） */
    public LlmConfig getLlm() {
        return llm;
    }

    /** 云端语音识别配置（未启用为 null） */
    public CloudAsr getCloudAsr() {
        return cloudAsr;
    }

    /** 按任务平台取用户 Cookie：douyin → 抖音 Cookie，youtube → YouTube Cookie，其余 → B 站 Cookie */
    /**
     * 用户 Cookie（按平台，未配置为 null）：只在请求该平台自己的站点时发送，绝不跨平台携带。
     * 小红书沿用 B 站 Cookie 存位（B 站卡片文案已注明）；其余平台无专属 Cookie 即 null。
     */
    public String cookieForPlatform(String platform) {
        String c = platformCookies.get(platform);
        if (c != null) {
            return c;
        }
        return (Platforms.BILIBILI.equals(platform) || Platforms.XHS.equals(platform))
                ? platformCookies.get(Platforms.BILIBILI) : null;
    }

    public Ops ops() {
        return ops;
    }

    public boolean noSummary() {
        // #93（2026-12-20）：账号级「仅生成文稿」或单任务级 skip_summary 任一为真即跳过总结
        // （#107 起导图由文稿生成：非显式重构导图时 MindmapStep 仍随 noSummary 跳过，见 MindmapStep.skip）
        if (task != null && task.getSkipSummary() != null && task.getSkipSummary() == 1) {
            return true;
        }
        return setting != null && setting.getNoSummary() != null && setting.getNoSummary() == 1;
    }

    /** 总结定位时间戳格式（用户设置，2026-10-16）：true=时间段（区间），false=单点（默认） */
    public boolean summaryTsRange() {
        return setting != null && "range".equalsIgnoreCase(setting.getSummaryTsMode());
    }

    /** 总结方式（用户设置，2026-12-28）：true=分段摘要（chunked），false=全文单次（默认；null/非法按全文） */
    public boolean summaryChunked() {
        return setting != null && "chunked".equalsIgnoreCase(setting.getSummaryMode());
    }

    /** 实际配置的总结方式归一值：full / chunked */
    public String summaryMode() {
        return summaryChunked() ? "chunked" : "full";
    }

    /** 内置标准总结的结构文案覆盖（2026-11-01，设置→总结模板修改）：null=用内置文案 */
    public String summaryDefaultTpl() {
        return setting == null ? null : setting.getSummaryDefaultTpl();
    }

    /** 内置灵活总结的结构文案覆盖（2026-11-01）：null=用内置文案 */
    public String summaryFlexibleTpl() {
        return setting == null ? null : setting.getSummaryFlexibleTpl();
    }

    /** 重新生成总结的显式请求：优先于 noSummary 设置 */
    public boolean forceSummary() {
        return forceSummary;
    }

    /** 重新生成文稿的显式请求：跳过平台字幕直读，强制语音识别 */
    public boolean forceAsr() {
        return forceAsr;
    }

    /** 说话人分离（2026-11-03，转写时区分不同声音）：仅火山豆包转写生效 */
    public boolean speakerDiarization() {
        return setting != null && setting.getSpeakerDiarization() != null && setting.getSpeakerDiarization() == 1;
    }

    /** 词块标注生成开关（2026-11-17，设置→供应商）：false=流水线不自动标注；显式请求（forceChunks）仍生成 */
    public boolean chunkAnnotation() {
        return setting == null || setting.getChunkAnnotation() == null || setting.getChunkAnnotation() == 1;
    }

    /** 文稿标点优先（2026-12-09，设置→视频与字幕）：true=平台字幕无标点时改走语音识别。
     *  B站 ai-zh 字幕轨实测 0 标点（同一视频 ai-en 74 个 / ai-ja 680 个），字幕直读会让文稿变成无句读长串；
     *  关闭（默认）则沿用字幕原文，任务秒级完成。 */
    public boolean punctPreferAsr() {
        return setting != null && setting.getPunctPreferAsr() != null && setting.getPunctPreferAsr() == 1;
    }

    /** 词块标注显式请求的一次性标志：优先于 chunkAnnotation 生成开关 */
    public boolean forceChunks() {
        return forceChunks;
    }

    /** 本次流水线是否由显式「重构」触发（有目标集合，步骤严格只跑被选中的目标） */
    public boolean regenScoped() {
        return regenTargets != null;
    }

    /** 指定步骤目标是否在本次重构目标内（非 regen 流程恒 true，按产物缺失自动续跑） */
    public boolean regenWants(String target) {
        return regenTargets == null || regenTargets.contains(target);
    }
}
