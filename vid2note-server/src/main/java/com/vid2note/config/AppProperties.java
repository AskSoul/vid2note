package com.vid2note.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@ConfigurationProperties(prefix = "vid2note")
public class AppProperties {

    private String masterKey;
    private final Jwt jwt = new Jwt();
    private final Pipeline pipeline = new Pipeline();
    private final Asr asr = new Asr();
    private final Llm llm = new Llm();
    private final FileCfg file = new FileCfg();
    private final Learn learn = new Learn();
    private final Mail mail = new Mail();
    private final Cors cors = new Cors();
    private final Cookie cookie = new Cookie();
    private final Buyer buyer = new Buyer();
    private final Ai ai = new Ai();
    private String kvMode = "redis";
    private String ytdlpBin = "yt-dlp";
    private String ffmpegBin = "ffmpeg";
    /** yt-dlp 代理（被墙平台用，如 http://host.docker.internal:7997）；空 = 直连 */
    private String ytdlpProxy = "";
    /** YouTube PO Token 提供器（bgutil HTTP server，如 http://bgutil-provider:4416）；空 = 不启用 */
    private String ytdlpPotUrl = "";

    public static class Jwt {
        private String secret;
        private Duration accessTtl = Duration.ofMinutes(15);
        private Duration refreshTtl = Duration.ofDays(7);

        public String getSecret() { return secret; }
        public void setSecret(String secret) { this.secret = secret; }
        public Duration getAccessTtl() { return accessTtl; }
        public void setAccessTtl(Duration accessTtl) { this.accessTtl = accessTtl; }
        public Duration getRefreshTtl() { return refreshTtl; }
        public void setRefreshTtl(Duration refreshTtl) { this.refreshTtl = refreshTtl; }
    }

    public static class Pipeline {
        /** 流水线线程池大小 = 全服务器同时处理的任务总数上限（每任务下载/转写/总结/导图全程占一条线程） */
        private int pipelineThreads = 6;
        /** 每用户同时执行任务上限：本地 ASR（FunASR sidecar 吃本机 CPU/GPU）用这个保守值 */
        private int maxConcurrentUserTasks = 2;
        /** 每用户同时执行任务上限：云端 ASR（语音识别走 API，本机只做下载/抽轨/调 API）时用这个放大值 */
        private int maxConcurrentUserTasksCloud = 6;
        private int downloadTimeoutMinutes = 30;
        private int metadataTimeoutSeconds = 30;
        private String callbackBaseUrl = "";
        private String internalToken = "dev-internal-token";

        public int getPipelineThreads() { return pipelineThreads; }
        public void setPipelineThreads(int v) { this.pipelineThreads = v; }
        public int getMaxConcurrentUserTasks() { return maxConcurrentUserTasks; }
        public void setMaxConcurrentUserTasks(int v) { this.maxConcurrentUserTasks = v; }
        public int getMaxConcurrentUserTasksCloud() { return maxConcurrentUserTasksCloud; }
        public void setMaxConcurrentUserTasksCloud(int v) { this.maxConcurrentUserTasksCloud = v; }
        public int getDownloadTimeoutMinutes() { return downloadTimeoutMinutes; }
        public void setDownloadTimeoutMinutes(int v) { this.downloadTimeoutMinutes = v; }
        public int getMetadataTimeoutSeconds() { return metadataTimeoutSeconds; }
        public void setMetadataTimeoutSeconds(int v) { this.metadataTimeoutSeconds = v; }
        public String getCallbackBaseUrl() { return callbackBaseUrl; }
        public void setCallbackBaseUrl(String v) { this.callbackBaseUrl = v; }
        public String getInternalToken() { return internalToken; }
        public void setInternalToken(String v) { this.internalToken = v; }
    }

    public static class Asr {
        private String sidecarUrl = "http://localhost:8800";

        public String getSidecarUrl() { return sidecarUrl; }
        public void setSidecarUrl(String v) { this.sidecarUrl = v; }
    }

    public static class Llm {
        private Duration connectTimeout = Duration.ofSeconds(10);
        private Duration readTimeout = Duration.ofSeconds(120);

        public Duration getConnectTimeout() { return connectTimeout; }
        public void setConnectTimeout(Duration v) { this.connectTimeout = v; }
        public Duration getReadTimeout() { return readTimeout; }
        public void setReadTimeout(Duration v) { this.readTimeout = v; }
    }

    public static class Learn {
        /** 内置词典下载源（依次尝试；ECDICT，MIT 可商用） */
        private List<String> dictDownloadUrls = new java.util.ArrayList<>();

        public List<String> getDictDownloadUrls() { return dictDownloadUrls; }
        public void setDictDownloadUrls(List<String> v) { this.dictDownloadUrls = v; }
    }

    public static class FileCfg {
        private String root = "./data/files";
        private int userQuotaGb = 5;

        public String getRoot() { return root; }
        public void setRoot(String v) { this.root = v; }
        public int getUserQuotaGb() { return userQuotaGb; }
        public void setUserQuotaGb(int v) { this.userQuotaGb = v; }
    }

    public static class Mail {
        private boolean enabled = false;
        private String from = "vid2note@example.com";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean v) { this.enabled = v; }
        public String getFrom() { return from; }
        public void setFrom(String v) { this.from = v; }
    }

    public static class Cors {
        private List<String> allowedOrigins = new ArrayList<>();

        public List<String> getAllowedOrigins() { return allowedOrigins; }
        public void setAllowedOrigins(List<String> v) { this.allowedOrigins = v; }
    }

    public static class Cookie {
        private String name = "v2n_rt";
        private boolean secure = false;

        public String getName() { return name; }
        public void setName(String v) { this.name = v; }
        public boolean isSecure() { return secure; }
        public void setSecure(boolean v) { this.secure = v; }
    }

    public static class Buyer {
        /** 买家在线 LLM 日限额（AI 讲解 + LLM 查词兜底共用计数；员工不受限） */
        private int llmDailyLimit = 30;

        public int getLlmDailyLimit() { return llmDailyLimit; }
        public void setLlmDailyLimit(int v) { this.llmDailyLimit = v; }
    }

    public static class Ai {
        /** AI 助手豁免名单（邮箱，全小写匹配）：命中=跳过管理员日限 + 成本护栏放宽（2026-11-17 #14）。
         *  默认空列表（开源版不内置任何个人邮箱）；需要时用 vid2note.ai.exempt-emails / 环境变量
         *  VID2NOTE_AI_EXEMPT_EMAILS（逗号分隔）配置。 */
        private List<String> exemptEmails = new ArrayList<>();

        public List<String> getExemptEmails() { return exemptEmails; }
        public void setExemptEmails(List<String> v) { this.exemptEmails = v == null ? new ArrayList<>() : v; }
    }

    public String getMasterKey() { return masterKey; }
    public void setMasterKey(String v) { this.masterKey = v; }
    public Jwt getJwt() { return jwt; }
    public Pipeline getPipeline() { return pipeline; }
    public Asr getAsr() { return asr; }
    public Llm getLlm() { return llm; }
    public Learn getLearn() { return learn; }

    public FileCfg getFile() { return file; }
    public Mail getMail() { return mail; }
    public Cors getCors() { return cors; }
    public Cookie getCookie() { return cookie; }
    public Buyer getBuyer() { return buyer; }
    public Ai getAi() { return ai; }
    public String getKvMode() { return kvMode; }
    public void setKvMode(String v) { this.kvMode = v; }
    public String getYtdlpBin() { return ytdlpBin; }
    public void setYtdlpBin(String v) { this.ytdlpBin = v; }
    public String getFfmpegBin() { return ffmpegBin; }
    public void setFfmpegBin(String v) { this.ffmpegBin = v; }
    public String getYtdlpProxy() { return ytdlpProxy; }
    public void setYtdlpProxy(String v) { this.ytdlpProxy = v == null ? "" : v.trim(); }
    public String getYtdlpPotUrl() { return ytdlpPotUrl; }
    public void setYtdlpPotUrl(String v) { this.ytdlpPotUrl = v == null ? "" : v.trim(); }
}
