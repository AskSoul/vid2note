package com.vid2note.asr;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.auth.LocalUserFilter;
import com.vid2note.common.exception.BizException;
import com.vid2note.config.AppProperties;
import com.vid2note.config.PortableCapabilities;
import com.vid2note.user.ProviderService;
import com.vid2note.user.UserProvider;
import com.vid2note.user.UserProviderMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Windows 便携版本地 ASR（FunASR）扩展包管理：
 * 下载（镜像可配、sha256 校验、进度/取消）→ 解压到 data/asr/ → 启动 Sidecar 进程 → 自动启用 local ASR 供应商。
 * 也支持上传本地 zip 安装、卸载、手动启动/停止 sidecar；状态供设置→供应商卡片轮询。
 * 仅 portable profile 注册；Docker/MySQL 版继续使用 compose 内置 asr-sidecar。
 */
@Service
@Profile("portable")
public class PortableAsrExtensionService {

    private static final Logger log = LoggerFactory.getLogger(PortableAsrExtensionService.class);

    public static final String STATE_NOT_INSTALLED = "NOT_INSTALLED";
    public static final String STATE_DOWNLOADING = "DOWNLOADING";
    public static final String STATE_VERIFYING = "VERIFYING";
    public static final String STATE_EXTRACTING = "EXTRACTING";
    public static final String STATE_INSTALLED = "INSTALLED";
    public static final String STATE_FAILED = "FAILED";

    private static final String MANIFEST_NAME = "asr-extension.json";
    private static final String INSTALLED_MARKER = "installed.json";
    private static final long MAX_DOWNLOAD_BYTES = 4L * 1024 * 1024 * 1024;
    private static final long MAX_EXTRACT_BYTES = 8L * 1024 * 1024 * 1024;

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private final AppProperties props;
    private final PortableCapabilities caps;
    private final ProviderService providerService;
    private final UserProviderMapper providerMapper;
    private final PortableAsrExtensionProperties extProps;
    private final ObjectMapper om;

    private final Path dataDir;
    private final Path asrDir;
    private final Path tmpDir;
    private final Path configDir;
    private final String sidecarBaseUrl;
    private final int sidecarPort;

    private volatile String state = STATE_NOT_INSTALLED;
    private volatile int progress = 0;
    private volatile long downloadedBytes = 0;
    private volatile long totalBytes = 0;
    private volatile String message = "";
    private volatile String error = null;
    private volatile String version = null;
    private volatile long installedBytes = 0;
    private volatile String sidecarError = null;
    private volatile String lastHealthDevice = null;
    private volatile boolean lastHealthModelLoaded = false;
    private volatile boolean lastHealthStub = false;
    private volatile Process sidecarProcess;

    private volatile InputStream currentDownload;
    private volatile Closeable currentZipOut;
    private volatile Thread installThread;
    private final AtomicBoolean cancelFlag = new AtomicBoolean(false);

    public record StatusVO(
            boolean portable,
            boolean installed,
            String state,
            int progress,
            long downloadedBytes,
            long totalBytes,
            String message,
            String error,
            String version,
            long installedBytes,
            boolean sidecarAlive,
            boolean sidecarHealthy,
            boolean modelLoaded,
            boolean stub,
            String device,
            boolean localActive,
            Long localProviderId,
            String sidecarError) {

        public static StatusVO notPortable() {
            return new StatusVO(false, false, STATE_NOT_INSTALLED, 0, 0, 0, "", null, null, 0,
                    false, false, false, false, null, false, null, null);
        }
    }

    private record HealthInfo(boolean ok, boolean modelLoaded, boolean stub, String device) {
        static HealthInfo down() {
            return new HealthInfo(false, false, false, null);
        }
    }

    private static final class CancelledException extends Exception {
    }

    public PortableAsrExtensionService(AppProperties props, PortableCapabilities caps,
                                       ProviderService providerService, UserProviderMapper providerMapper,
                                       PortableAsrExtensionProperties extProps, ObjectMapper om) {
        this.props = props;
        this.caps = caps;
        this.providerService = providerService;
        this.providerMapper = providerMapper;
        this.extProps = extProps;
        this.om = om;
        this.dataDir = caps.dataDir();
        this.asrDir = caps.asrDir();
        this.tmpDir = dataDir.resolve("tmp");
        this.configDir = dataDir.resolve("config");
        String base = props.getAsr().getSidecarUrl();
        if (base == null || base.isBlank()) {
            base = "http://127.0.0.1:8800";
        }
        this.sidecarBaseUrl = base.replaceAll("/+$", "");
        this.sidecarPort = parsePort(this.sidecarBaseUrl);
    }

    @PostConstruct
    public void init() {
        try {
            Files.createDirectories(tmpDir);
            cleanupOldTmp();
        } catch (Exception e) {
            log.debug("清理扩展包临时目录失败: {}", e.toString());
        }
        killStaleSidecarPid();
        if (isInstalledFs()) {
            state = STATE_INSTALLED;
            loadInstalledMeta();
            progress = 100;
            message = "已安装";
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (isInstalledFs()) {
            state = STATE_INSTALLED;
            loadInstalledMeta();
            try {
                startSidecarInternal();
            } catch (Exception e) {
                sidecarError = rootMessage(e);
                log.warn("便携版本地 ASR Sidecar 启动失败: {}", sidecarError);
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        stopSidecarInternal();
    }

    // ================= 对外接口 =================

    public StatusVO status() {
        boolean installed = isInstalledFs();
        HealthInfo h = installed ? checkHealth() : HealthInfo.down();
        if (installed) {
            lastHealthModelLoaded = h.modelLoaded();
            lastHealthStub = h.stub();
            lastHealthDevice = h.device();
        }
        String cur = state;
        if (installed && !isBusy(cur)) {
            cur = STATE_INSTALLED;
        } else if (!installed && !isBusy(cur) && !STATE_FAILED.equals(cur)) {
            cur = STATE_NOT_INSTALLED;
        }
        Process p = sidecarProcess;
        boolean sidecarAlive = (p != null && p.isAlive()) || h.ok();
        boolean localActive = providerService.isLocalAsrActive(LocalUserFilter.LOCAL_USER_ID);
        Long localProviderId = providerService.localProviderId(LocalUserFilter.LOCAL_USER_ID);
        int pct = cur.equals(STATE_INSTALLED) ? 100 : progress;
        return new StatusVO(true, installed, cur, pct, downloadedBytes, totalBytes,
                message, error, version, installedBytes, sidecarAlive, h.ok(),
                h.ok() ? h.modelLoaded() : lastHealthModelLoaded,
                h.ok() ? h.stub() : lastHealthStub,
                h.ok() ? h.device() : lastHealthDevice,
                localActive, localProviderId, sidecarError);
    }

    public synchronized StatusVO startInstall() {
        if (isBusy(state)) {
            throw new BizException("本地语音识别扩展包正在下载/安装中");
        }
        if (isInstalledFs()) {
            throw new BizException("本地语音识别扩展包已安装；如需重装请先卸载");
        }
        List<String> urls = resolveUrls();
        if (urls.isEmpty()) {
            throw new BizException("未配置本地语音识别扩展包下载地址（可配置镜像或使用「从文件安装」）");
        }
        cancelFlag.set(false);
        error = null;
        version = null;
        downloadedBytes = 0;
        totalBytes = 0;
        progress = 0;
        message = "准备下载扩展包…";
        state = STATE_DOWNLOADING;
        Thread t = new Thread(() -> runDownloadInstall(urls), "asr-ext-install");
        t.setDaemon(true);
        installThread = t;
        t.start();
        return status();
    }

    public synchronized StatusVO startInstallFromUpload(Path uploadedZip, String originalName) {
        if (isBusy(state)) {
            throw new BizException("本地语音识别扩展包正在下载/安装中");
        }
        if (isInstalledFs()) {
            throw new BizException("本地语音识别扩展包已安装；如需重装请先卸载");
        }
        cancelFlag.set(false);
        error = null;
        version = null;
        downloadedBytes = 0;
        totalBytes = 0;
        progress = 0;
        message = "准备安装本地扩展包…";
        state = STATE_VERIFYING;
        Thread t = new Thread(() -> runLocalInstall(uploadedZip, originalName), "asr-ext-install-file");
        t.setDaemon(true);
        installThread = t;
        t.start();
        return status();
    }

    public StatusVO cancelInstall() {
        if (!isBusy(state)) {
            return status();
        }
        cancelFlag.set(true);
        try {
            InputStream in = currentDownload;
            if (in != null) {
                in.close();
            }
        } catch (Exception ignored) { /* 关闭解压流失败可忽略 */
        }
        try {
            Closeable out = currentZipOut;
            if (out != null) {
                out.close();
            }
        } catch (Exception ignored) { /* 关闭解压输出流失败可忽略 */
        }
        return status();
    }

    public synchronized StatusVO uninstall() {
        if (isBusy(state)) {
            throw new BizException("正在下载或安装中，请先取消后再卸载");
        }
        stopSidecarInternal();
        deleteTreeWithRetry(asrDir);
        providerService.removeLocalAsr(LocalUserFilter.LOCAL_USER_ID);
        state = STATE_NOT_INSTALLED;
        progress = 0;
        downloadedBytes = 0;
        totalBytes = 0;
        message = "已卸载";
        error = null;
        version = null;
        installedBytes = 0;
        sidecarError = null;
        lastHealthModelLoaded = false;
        lastHealthStub = false;
        lastHealthDevice = null;
        return status();
    }

    public StatusVO activateLocal() {
        if (!isInstalledFs()) {
            throw new BizException("本地语音识别扩展包尚未安装");
        }
        providerService.activateLocalAsr(LocalUserFilter.LOCAL_USER_ID);
        return status();
    }

    public StatusVO startSidecar() {
        if (!isInstalledFs()) {
            throw new BizException("本地语音识别扩展包尚未安装");
        }
        startSidecarInternal();
        return status();
    }

    public StatusVO stopSidecar() {
        stopSidecarInternal();
        return status();
    }

    // ================= 安装流程 =================

    private void runDownloadInstall(List<String> urls) {
        Path tmpZip = null;
        try {
            Files.createDirectories(tmpDir);
            String lastErr = null;
            for (String url : urls) {
                if (cancelFlag.get()) {
                    throw new CancelledException();
                }
                tmpZip = tmpDir.resolve("asr-download-" + UUID.randomUUID() + ".zip.part");
                try {
                    String expected = resolveExpectedSha(url);
                    downloadToFile(url, tmpZip, expected);
                    if (cancelFlag.get()) {
                        throw new CancelledException();
                    }
                    state = STATE_EXTRACTING;
                    progress = 99;
                    message = "解压扩展包…";
                    installFromZip(tmpZip, url, expected);
                    try {
                        Files.deleteIfExists(tmpZip);
                    } catch (Exception ignored) { /* 删除临时 zip 失败可忽略 */
                    }
                    finishInstall();
                    return;
                } catch (CancelledException e) {
                    throw e;
                } catch (Exception e) {
                    lastErr = rootMessage(e);
                    log.warn("扩展包下载源失败: url={}, err={}", url, lastErr);
                    try {
                        if (tmpZip != null) {
                            Files.deleteIfExists(tmpZip);
                        }
                    } catch (Exception ignored) { /* 清理临时 zip 失败可忽略 */
                    }
                    tmpZip = null;
                }
            }
            throw new BizException(lastErr == null ? "下载失败" : lastErr);
        } catch (CancelledException e) {
            deleteQuietly(tmpZip);
            if (!isInstalledFs()) {
                state = STATE_NOT_INSTALLED;
                progress = 0;
                downloadedBytes = 0;
                totalBytes = 0;
                message = "已取消下载";
                error = null;
            }
            log.info("本地 ASR 扩展包下载已取消");
        } catch (Exception e) {
            deleteQuietly(tmpZip);
            if (!isInstalledFs()) {
                state = STATE_FAILED;
                error = rootMessage(e);
                message = "安装失败";
                log.warn("本地 ASR 扩展包下载安装失败: {}", error);
            }
        } finally {
            currentDownload = null;
            currentZipOut = null;
        }
    }

    private void runLocalInstall(Path uploadedZip, String originalName) {
        try {
            Files.createDirectories(tmpDir);
            if (uploadedZip == null || !Files.isRegularFile(uploadedZip)) {
                throw new BizException("上传文件不存在");
            }
            String sha = sha256File(uploadedZip);
            String cfgSha = configuredSha();
            if (!cfgSha.isBlank() && !cfgSha.equalsIgnoreCase(sha)) {
                throw new BizException("扩展包 sha256 校验失败（期望 " + cfgSha + "，实际 " + sha + "）");
            }
            state = STATE_EXTRACTING;
            progress = 50;
            message = "解压扩展包…";
            installFromZip(uploadedZip, "local-upload(" + (originalName == null ? "zip" : originalName) + ")", sha);
            deleteQuietly(uploadedZip);
            finishInstall();
        } catch (CancelledException e) {
            deleteQuietly(uploadedZip);
            if (!isInstalledFs()) {
                state = STATE_NOT_INSTALLED;
                progress = 0;
                message = "已取消安装";
                error = null;
            }
        } catch (Exception e) {
            deleteQuietly(uploadedZip);
            if (!isInstalledFs()) {
                state = STATE_FAILED;
                error = rootMessage(e);
                message = "安装失败";
                log.warn("本地 ASR 扩展包本地上传安装失败: {}", error);
            }
        } finally {
            currentZipOut = null;
        }
    }

    private void finishInstall() {
        // 保持 EXTRACTING 态直到 sidecar 拉起与本地供应商启用都完成，避免前端轮询看到中间态
        loadInstalledMeta();
        try {
            startSidecarInternal();
        } catch (Exception e) {
            sidecarError = rootMessage(e);
            log.warn("本地 ASR Sidecar 启动失败（安装已完成，可稍后重试启动）: {}", sidecarError);
        }
        try {
            providerService.activateLocalAsr(LocalUserFilter.LOCAL_USER_ID);
        } catch (Exception e) {
            log.warn("自动启用本地 ASR 供应商失败（可在页面手动启用）: {}", e.toString());
        }
        downloadedBytes = 0;
        totalBytes = 0;
        error = null;
        progress = 100;
        message = "已安装";
        state = STATE_INSTALLED;
    }

    private String resolveExpectedSha(String url) throws Exception {
        String cfg = configuredSha();
        if (!cfg.isBlank()) {
            return cfg.toLowerCase(Locale.ROOT);
        }
        String shaUrl = url + ".sha256";
        HttpRequest req = HttpRequest.newBuilder(URI.create(shaUrl))
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) {
            throw new BizException("无法获取校验文件（" + shaUrl + " HTTP " + resp.statusCode() + "）");
        }
        String body = resp.body() == null ? "" : resp.body().trim();
        String token = body.split("\\s+")[0].toLowerCase(Locale.ROOT);
        if (!token.matches("[0-9a-f]{64}")) {
            throw new BizException("扩展包校验文件格式无效（" + shaUrl + "）");
        }
        return token;
    }

    private void downloadToFile(String url, Path dest, String expectedSha) throws Exception {
        log.info("开始下载本地 ASR 扩展包: {}", url);
        message = "连接下载源…";
        progress = 0;
        downloadedBytes = 0;
        totalBytes = 0;
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(30))
                .GET()
                .build();
        HttpResponse<InputStream> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() / 100 != 2) {
            try {
                resp.body().close();
            } catch (Exception ignored) { /* 关闭失败响应体失败可忽略 */
            }
            throw new BizException("下载失败：HTTP " + resp.statusCode());
        }
        long len = resp.headers().firstValueAsLong("Content-Length").orElse(-1L);
        totalBytes = len > 0 ? len : 0;
        if (totalBytes > MAX_DOWNLOAD_BYTES) {
            try {
                resp.body().close();
            } catch (Exception ignored) { /* 关闭超限响应体失败可忽略 */
            }
            throw new BizException("扩展包过大（超过 4GB 上限）");
        }
        message = "下载扩展包…";
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[64 * 1024];
        long done = 0;
        try (InputStream in = resp.body();
             OutputStream out = Files.newOutputStream(dest)) {
            currentDownload = in;
            int n;
            while ((n = in.read(buf)) != -1) {
                if (cancelFlag.get()) {
                    throw new CancelledException();
                }
                out.write(buf, 0, n);
                digest.update(buf, 0, n);
                done += n;
                if (done > MAX_DOWNLOAD_BYTES) {
                    throw new BizException("扩展包过大（超过 4GB 上限）");
                }
                downloadedBytes = done;
                if (totalBytes > 0) {
                    progress = (int) Math.min(99, done * 100 / totalBytes);
                }
            }
        } catch (IOException e) {
            if (cancelFlag.get()) {
                throw new CancelledException();
            }
            throw e;
        } finally {
            currentDownload = null;
        }
        if (cancelFlag.get()) {
            throw new CancelledException();
        }
        state = STATE_VERIFYING;
        message = "校验文件完整性…";
        progress = 99;
        String actual = HexFormat.of().formatHex(digest.digest());
        if (!actual.equalsIgnoreCase(expectedSha)) {
            throw new BizException("sha256 校验失败（期望 " + expectedSha + "，实际 " + actual + "）");
        }
        log.info("本地 ASR 扩展包下载完成并校验通过: {} bytes", done);
    }

    private void installFromZip(Path zipPath, String source, String sha) throws Exception {
        Path extractDir = tmpDir.resolve("asr-extract-" + UUID.randomUUID());
        Files.createDirectories(extractDir);
        try {
            unzipSafely(zipPath, extractDir);
            if (cancelFlag.get()) {
                throw new CancelledException();
            }
            Path manifestDir = findManifestDir(extractDir);
            if (manifestDir == null) {
                throw new BizException("扩展包内缺少 " + MANIFEST_NAME + "，不是有效的 Vid2Note 本地语音识别扩展包");
            }
            JsonNode manifest = om.readTree(Files.readString(manifestDir.resolve(MANIFEST_NAME), StandardCharsets.UTF_8));
            String entry = manifest.path("entry").asText("");
            if (entry.isBlank()) {
                throw new BizException(MANIFEST_NAME + " 缺少入口程序 entry");
            }
            Path entryPath = manifestDir.resolve(entry).normalize();
            if (!entryPath.startsWith(manifestDir) || !Files.isRegularFile(entryPath)) {
                throw new BizException("扩展包入口程序不存在：" + entry);
            }
            long bytes = dirSize(manifestDir);
            String ver = manifest.path("version").asText("");
            stopSidecarInternal();
            deleteTreeWithRetry(asrDir);
            Files.createDirectories(asrDir.getParent());
            try {
                Files.move(manifestDir, asrDir, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) { /* 不支持原子移动时回退普通移动 */
                Files.move(manifestDir, asrDir);
            }
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("version", ver);
            meta.put("source", source);
            meta.put("sha256", sha);
            meta.put("installedAt", Instant.now().toString());
            meta.put("installedBytes", bytes);
            Files.writeString(asrDir.resolve(INSTALLED_MARKER), om.writeValueAsString(meta), StandardCharsets.UTF_8);
            version = ver;
            installedBytes = bytes;
            log.info("本地 ASR 扩展包安装完成: version={}, bytes={}, source={}", ver, bytes, source);
        } finally {
            deleteTreeWithRetry(extractDir);
        }
    }

    private void unzipSafely(Path zipPath, Path destDir) throws Exception {
        long total = 0;
        byte[] buf = new byte[64 * 1024];
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(Files.newInputStream(zipPath)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (cancelFlag.get()) {
                    throw new CancelledException();
                }
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.matches("^[A-Za-z]:.*")) {
                    throw new BizException("扩展包内包含非法路径：" + name);
                }
                for (String seg : name.split("/")) {
                    if ("..".equals(seg)) {
                        throw new BizException("扩展包内包含非法路径：" + name);
                    }
                }
                Path out = destDir.resolve(name).normalize();
                if (!out.startsWith(destDir)) {
                    throw new BizException("扩展包内包含非法路径：" + name);
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(out);
                    continue;
                }
                if (out.getParent() != null) {
                    Files.createDirectories(out.getParent());
                }
                try (OutputStream os = Files.newOutputStream(out)) {
                    currentZipOut = os;
                    int n;
                    while ((n = zis.read(buf)) != -1) {
                        if (cancelFlag.get()) {
                            throw new CancelledException();
                        }
                        os.write(buf, 0, n);
                        total += n;
                        if (total > MAX_EXTRACT_BYTES) {
                            throw new BizException("扩展包解压后超过 8GB 上限");
                        }
                    }
                } finally {
                    currentZipOut = null;
                }
                zis.closeEntry();
            }
        } catch (IOException e) {
            if (cancelFlag.get()) {
                throw new CancelledException();
            }
            throw e;
        }
    }

    private Path findManifestDir(Path root) throws IOException {
        if (Files.isRegularFile(root.resolve(MANIFEST_NAME))) {
            return root;
        }
        try (var stream = Files.walk(root, 2)) {
            return stream.filter(p -> Files.isRegularFile(p) && MANIFEST_NAME.equals(p.getFileName().toString()))
                    .map(Path::getParent)
                    .findFirst().orElse(null);
        }
    }

    // ================= Sidecar 进程管理 =================

    private synchronized boolean startSidecarInternal() {
        if (!isInstalledFs()) {
            throw new BizException("本地语音识别扩展包尚未安装");
        }
        Process existing = sidecarProcess;
        if (existing != null && existing.isAlive()) {
            return true;
        }
        HealthInfo h = checkHealth();
        if (h.ok()) {
            // 已有可用的 sidecar（可能是上次残留/外部启动）：直接采用，不再起第二个
            return true;
        }
        sidecarError = null;
        try {
            JsonNode manifest = om.readTree(Files.readString(asrDir.resolve(MANIFEST_NAME), StandardCharsets.UTF_8));
            String entry = manifest.path("entry").asText("");
            String workDir = manifest.path("workDir").asText("");
            Path entryPath = asrDir.resolve(entry).normalize();
            if (entry.isBlank() || !entryPath.startsWith(asrDir) || !Files.isRegularFile(entryPath)) {
                sidecarError = "扩展包入口程序不存在：" + entry;
                return false;
            }
            Path baseDir = workDir.isBlank() ? asrDir : asrDir.resolve(workDir).normalize();
            if (!baseDir.startsWith(asrDir) || !Files.isDirectory(baseDir)) {
                baseDir = asrDir;
            }
            List<String> cmd = new ArrayList<>();
            cmd.add(entryPath.toString());
            JsonNode args = manifest.path("args");
            if (args.isArray()) {
                for (JsonNode a : args) {
                    cmd.add(a.asText("")
                            .replace("{port}", String.valueOf(sidecarPort))
                            .replace("{asrDir}", asrDir.toString()));
                }
            }
            Path logsDir = asrDir.resolve("logs");
            Files.createDirectories(logsDir);
            Path logFile = logsDir.resolve("sidecar.log");
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(baseDir.toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
            Map<String, String> env = pb.environment();
            env.put("ASR_DEVICE", env.getOrDefault("ASR_DEVICE", "cpu"));
            env.put("ASR_PORT", String.valueOf(sidecarPort));
            env.put("MODELSCOPE_CACHE", asrDir.resolve("models").toString());
            env.put("HF_HOME", asrDir.resolve("hf").toString());
            env.put("PYTHONUNBUFFERED", "1");
            env.put("PYTHONUTF8", "1");
            env.put("PYTHONIOENCODING", "utf-8");
            Path binDir = portableBinDir();
            if (binDir != null) {
                String pathKey = env.keySet().stream().filter(k -> k.equalsIgnoreCase("PATH")).findFirst().orElse("PATH");
                String oldPath = env.get(pathKey);
                env.put(pathKey, binDir + java.io.File.pathSeparator + (oldPath == null ? "" : oldPath));
            }
            JsonNode extraEnv = manifest.path("env");
            if (extraEnv.isObject()) {
                extraEnv.fields().forEachRemaining(e -> env.put(e.getKey(), e.getValue().asText("")));
            }
            Process p = pb.start();
            sidecarProcess = p;
            Files.writeString(asrDir.resolve("sidecar.pid"), String.valueOf(p.pid()), StandardCharsets.UTF_8);
            log.info("本地 ASR Sidecar 已启动: pid={}, cmd={}", p.pid(), String.join(" ", cmd));
            return true;
        } catch (Exception e) {
            sidecarError = rootMessage(e);
            log.warn("本地 ASR Sidecar 启动失败: {}", sidecarError);
            return false;
        }
    }

    private synchronized void stopSidecarInternal() {
        Process p = sidecarProcess;
        sidecarProcess = null;
        if (p != null) {
            try {
                p.descendants().forEach(ph -> {
                    try {
                        ph.destroy();
                    } catch (Exception ignored) { /* 停止旧进程前清理失败可忽略 */
                    }
                });
                p.destroy();
                if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                    p.descendants().forEach(ph -> {
                        try {
                            ph.destroyForcibly();
                        } catch (Exception ignored) { /* 强制停止旧进程失败可忽略 */
                        }
                    });
                    p.destroyForcibly();
                    p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS);
                }
            } catch (Exception ignored) { /* 等待旧进程退出超时可忽略 */
            }
        }
        killStaleSidecarPid();
        try {
            Files.deleteIfExists(asrDir.resolve("sidecar.pid"));
        } catch (Exception ignored) { /* 删除 sidecar.pid 失败可忽略 */
        }
    }

    private void killStaleSidecarPid() {
        Path pidFile = asrDir.resolve("sidecar.pid");
        if (!Files.isRegularFile(pidFile)) {
            return;
        }
        try {
            long pid = Long.parseLong(Files.readString(pidFile, StandardCharsets.UTF_8).trim());
            ProcessHandle.of(pid).ifPresent(ph -> {
                try {
                    String cmd = ph.info().commandLine().orElse("");
                    String cmdLower = cmd.toLowerCase(Locale.ROOT);
                    if (cmdLower.contains(asrDir.toString().toLowerCase(Locale.ROOT))
                            || cmdLower.contains("uvicorn") || cmdLower.contains("asr-sidecar")
                            || cmdLower.contains("python")) {
                        ph.descendants().forEach(d -> {
                            try {
                                d.destroyForcibly();
                            } catch (Exception ignored) { /* 停止 sidecar 进程失败可忽略 */
                            }
                        });
                        ph.destroy();
                        try {
                            ph.onExit().get(2, java.util.concurrent.TimeUnit.SECONDS);
                        } catch (Exception ignored) { /* 等待 sidecar 退出超时可忽略 */
                        }
                        if (ph.isAlive()) {
                            ph.destroyForcibly();
                        }
                    }
                } catch (Exception ignored) { /* 等待进程退出中断可忽略 */
                }
            });
        } catch (Exception ignored) { /* 清理旧进程句柄失败可忽略 */
        }
        try {
            Files.deleteIfExists(pidFile);
        } catch (Exception ignored) { /* 删除 pid 文件失败可忽略 */
        }
    }

    private HealthInfo checkHealth() {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(sidecarBaseUrl + "/health"))
                    .timeout(Duration.ofMillis(1200))
                    .GET()
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                return HealthInfo.down();
            }
            JsonNode n = om.readTree(resp.body());
            return new HealthInfo(true,
                    n.path("model_loaded").asBoolean(false),
                    n.path("stub").asBoolean(false),
                    n.path("device").asText(null));
        } catch (Exception e) { /* 健康检查解析失败返回 down */
            return HealthInfo.down();
        }
    }

    // ================= 配置/工具 =================

    private List<String> resolveUrls() {
        Set<String> out = new LinkedHashSet<>();
        String singleEnv = System.getenv("VID2NOTE_ASR_EXTENSION_URL");
        if (singleEnv != null && !singleEnv.isBlank()) {
            for (String u : singleEnv.split("[,\\r\\n]+")) {
                if (!u.isBlank()) {
                    out.add(u.trim());
                }
            }
        }
        Path mirrorFile = configDir.resolve("asr-extension-urls.txt");
        if (Files.isRegularFile(mirrorFile)) {
            try {
                for (String line : Files.readAllLines(mirrorFile, StandardCharsets.UTF_8)) {
                    String t = line.trim();
                    if (!t.isEmpty() && !t.startsWith("#")) {
                        out.add(t);
                    }
                }
            } catch (Exception e) {
                log.warn("读取镜像配置失败: {}", mirrorFile);
            }
        }
        for (String u : extProps.getUrls()) {
            if (u != null && !u.isBlank()) {
                out.add(u.trim());
            }
        }
        return new ArrayList<>(out);
    }

    private String configuredSha() {
        String s = extProps.getSha256();
        if (s != null && !s.isBlank()) {
            return s.trim().toLowerCase(Locale.ROOT);
        }
        String env = System.getenv("VID2NOTE_ASR_EXTENSION_SHA256");
        return env == null ? "" : env.trim().toLowerCase(Locale.ROOT);
    }

    private Path portableBinDir() {
        try {
            Path ff = Path.of(props.getFfmpegBin()).toAbsolutePath().normalize();
            Path parent = ff.getParent();
            if (parent != null && Files.isDirectory(parent)) {
                return parent;
            }
        } catch (Exception ignored) { /* 目录扫描失败回退上级 bin 目录 */
        }
        Path fallback = dataDir.getParent() == null ? null : dataDir.getParent().resolve("bin");
        return fallback != null && Files.isDirectory(fallback) ? fallback : null;
    }

    private boolean isInstalledFs() {
        return Files.isRegularFile(asrDir.resolve(INSTALLED_MARKER))
                && Files.isRegularFile(asrDir.resolve(MANIFEST_NAME));
    }

    private void loadInstalledMeta() {
        try {
            Path marker = asrDir.resolve(INSTALLED_MARKER);
            if (!Files.isRegularFile(marker)) {
                return;
            }
            JsonNode m = om.readTree(Files.readString(marker, StandardCharsets.UTF_8));
            version = m.path("version").asText(null);
            installedBytes = m.path("installedBytes").asLong(0);
        } catch (Exception ignored) { log.debug("读取扩展包 manifest 失败: {}", ignored.getClass().getSimpleName());
        }
    }

    private void cleanupOldTmp() {
        if (!Files.isDirectory(tmpDir)) {
            return;
        }
        try (var s = Files.list(tmpDir)) {
            s.filter(p -> {
                String n = p.getFileName().toString();
                return n.startsWith("asr-download-") || n.startsWith("asr-upload-") || n.startsWith("asr-extract-");
            }).forEach(p -> deleteTreeWithRetry(p));
        } catch (Exception ignored) { /* 清理临时下载目录失败可忽略 */
        }
    }

    private static boolean isBusy(String s) {
        return STATE_DOWNLOADING.equals(s) || STATE_VERIFYING.equals(s) || STATE_EXTRACTING.equals(s);
    }

    private static int parsePort(String base) {
        try {
            int p = URI.create(base).getPort();
            return p > 0 ? p : 8800;
        } catch (Exception e) { log.debug("解析 Sidecar 端口失败，回退默认 8800: {}", e.getClass().getSimpleName());
            return 8800;
        }
    }

    private static String sha256File(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[64 * 1024];
        try (InputStream in = Files.newInputStream(file)) {
            int n;
            while ((n = in.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static long dirSize(Path dir) {
        try (var s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).mapToLong(p -> {
                try {
                    return Files.size(p);
                } catch (IOException e) {
                    return 0;
                }
            }).sum();
        } catch (IOException e) {
            return 0;
        }
    }

    private static void deleteQuietly(Path p) {
        if (p != null) {
            try {
                Files.deleteIfExists(p);
            } catch (Exception ignored) { /* 删除临时文件失败可忽略 */
            }
        }
    }

    private static void deleteTreeWithRetry(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        for (int attempt = 0; attempt < 6; attempt++) {
            try {
                deleteTree(dir);
                return;
            } catch (Exception e) { /* 删除目录失败稍后重试 */
                try {
                    Thread.sleep(250);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        deleteTree(dir);
    }

    private static void deleteTree(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException e) {
            throw new IllegalStateException("删除目录失败: " + dir, e);
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        String m = t.getMessage();
        return t.getClass().getSimpleName() + (m == null || m.isBlank() ? "" : ": " + m);
    }
}
