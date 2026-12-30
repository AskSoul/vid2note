package com.vid2note.user;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.net.InetSocketAddress;
import java.security.cert.X509Certificate;

/**
 * 「手机连接」弹窗打开时的局域网状态探测（2026-12-26）：
 * 从后端容器探测当前二维码 IP 的 8443 端口是否可达，并检查服务端实际出示的证书 SAN 是否覆盖该 IP
 * （证书由本机 CA 自签，这里只读取证书内容做 SAN/有效期校验，不校验信任链）。
 * 失败一律优雅返回（不抛 500、不把 IP 以外信息暴露给前端、无用户可控端口/路径）。
 */
@Service
public class LanStatusService {

    private static final Logger log = LoggerFactory.getLogger(LanStatusService.class);
    private static final int PORT = 8443;
    private static final int TIMEOUT_MS = 1500;

    /** 只读状态：reachable=端口可建立 TLS 连接；certMatchesIp=实际证书 SAN 覆盖该 IP */
    public record LanStatusVO(String ip, boolean reachable, boolean certMatchesIp, String message) {
    }

    public LanStatusVO status(String ip) {
        String target = ip == null ? "" : ip.trim();
        if (!LanStatusSupport.isPrivateIpv4(target)) {
            return new LanStatusVO(target, false, false, "INVALID_IP");
        }
        try (SSLSocket socket = createSocket(target)) {
            socket.connect(new InetSocketAddress(target, PORT), TIMEOUT_MS);
            socket.setSoTimeout(TIMEOUT_MS);
            socket.startHandshake();
            X509Certificate cert = (X509Certificate) socket.getSession().getPeerCertificates()[0];
            boolean covers = LanStatusSupport.certCoversIp(cert, target);
            return new LanStatusVO(target, true, covers, covers ? "OK" : "CERT_MISMATCH");
        } catch (Exception e) {
            if (log.isDebugEnabled()) {
                log.debug("局域网状态探测失败: ip={}, {}", target, e.getClass().getSimpleName());
            }
            return new LanStatusVO(target, false, false, "UNREACHABLE");
        }
    }

    private static SSLSocket createSocket(String ip) throws Exception {
        TrustManager[] trustAll = new TrustManager[]{new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }};
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, trustAll, null);
        return (SSLSocket) ctx.getSocketFactory().createSocket();
    }
}
