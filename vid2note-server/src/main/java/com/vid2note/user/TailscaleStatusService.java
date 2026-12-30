package com.vid2note.user;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Tailscale 本机自动检测（2026-12-26 #99）：
 * Windows 便携版后端在本机运行时，调本机 Tailscale CLI 读取节点 DNSName 与 serve HTTPS 状态；
 * Docker 容器内通常没有 CLI 或访问不到宿主机 Tailscale，此时优雅返回 detected=false（前端回退手动地址/引导）。
 *
 * 安全：ProcessBuilder 固定参数（不接收任何用户输入、无 shell 拼接），短超时（≤2s），
 * 失败/异常吞掉返回 {detected:false}，不把 CLI 原始输出写日志/响应。
 */
@Service
public class TailscaleStatusService {

    private static final Logger log = LoggerFactory.getLogger(TailscaleStatusService.class);
    private static final long CMD_TIMEOUT_MS = 1500;
    private static final String WIN_CLI = "C:\\Program Files\\Tailscale\\tailscale.exe";

    /** 只读响应：detected=本机检测到已通过 tailscale serve 暴露 HTTPS 的可访问地址；url 无则 null */
    public record TailscaleStatusVO(boolean detected, String url) {
    }

    public TailscaleStatusVO status() {
        try {
            String exe = cliPath();
            if (exe == null) {
                return new TailscaleStatusVO(false, null);
            }
            String statusJson = run(exe, List.of(exe, "status", "--json"));
            if (TailscaleSupport.parseOnlineDnsName(statusJson) == null) {
                return new TailscaleStatusVO(false, null);
            }
            String serveJson = run(exe, List.of(exe, "serve", "status", "--json"));
            String serveText = null;
            if (!TailscaleSupport.serveJsonExposesHttps(serveJson)) {
                serveText = run(exe, List.of(exe, "serve", "status"));
            }
            String url = TailscaleSupport.detectUrl(statusJson, serveJson, serveText);
            return url != null ? new TailscaleStatusVO(true, url) : new TailscaleStatusVO(false, null);
        } catch (Exception e) {
            if (log.isDebugEnabled()) {
                log.debug("Tailscale 自动检测不可用: {}", e.getClass().getSimpleName());
            }
            return new TailscaleStatusVO(false, null);
        }
    }

    /** 找本机 CLI：Windows 便携版优先固定安装路径，其余（含 Linux/macOS）走 PATH 的 tailscale */
    private static String cliPath() {
        if (isWindows()) {
            Path fixed = Path.of(WIN_CLI);
            if (Files.isRegularFile(fixed) && Files.isExecutable(fixed)) {
                return fixed.toString();
            }
        }
        return "tailscale";
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    /** 运行固定参数命令并取 stdout；超时/非 0 退出/启动失败返回 null（不抛给调用方） */
    private static String run(String exe, List<String> command) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(false);
            p = pb.start();
            try {
                p.getOutputStream().close();
            } catch (Exception ignored) {
                // 忽略 stdin 关闭异常
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Process proc = p;
            Thread reader = new Thread(() -> {
                try (InputStream in = proc.getInputStream()) {
                    in.transferTo(out);
                } catch (Exception ignored) {
                    // 读取中断按空输出处理
                }
            }, "tailscale-cli-reader");
            reader.setDaemon(true);
            reader.start();
            boolean done = p.waitFor(CMD_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (!done) {
                p.destroyForcibly();
                reader.join(200);
                return null;
            }
            reader.join(200);
            if (p.exitValue() != 0) {
                return null;
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            if (p != null) {
                try {
                    p.destroyForcibly();
                } catch (Exception ignored) {
                    // 忽略销毁异常
                }
            }
            return null;
        }
    }
}
