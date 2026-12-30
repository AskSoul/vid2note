package com.vid2note.user;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Iterator;
import java.util.Map;

/**
 * Tailscale 本机 CLI 输出解析纯函数（2026-12-26 #99）：不碰进程/网络，供 TailscaleStatusService 与单测复用。
 *
 * 口径：
 * - `tailscale status --json` 取 Self.DNSName（去末尾点）与 Self.Online；
 * - `tailscale serve status --json` 确认存在 HTTPS 端口（TCP.*.HTTPS=true）且 handler 反代到本机 8801；
 * - 旧版/异常时文本兜底：同时出现 https:// 与 8801 代理行。
 * 任何输入非法/缺失都返回 null/false（不抛异常、不输出敏感原文）。
 */
final class TailscaleSupport {

    private static final ObjectMapper OM = new ObjectMapper();
    private static final String LOCAL_PROXY_PORT = "8801";

    private TailscaleSupport() {
    }

    /** 从 `tailscale status --json` 解析 Self.DNSName；节点离线/字段缺失/JSON 非法返回 null */
    static String parseOnlineDnsName(String statusJson) {
        if (statusJson == null || statusJson.isBlank()) {
            return null;
        }
        try {
            JsonNode self = OM.readTree(statusJson).path("Self");
            if (!self.path("Online").asBoolean(false)) {
                return null;
            }
            return normalizeDnsName(self.path("DNSName").asText(""));
        } catch (Exception e) {
            return null;
        }
    }

    /** DNSName 去空白/末尾点，并做最基本的字符校验（只允许主机名字符，防拼接出奇怪 URL） */
    static String normalizeDnsName(String raw) {
        if (raw == null) {
            return null;
        }
        String dns = raw.trim();
        while (dns.endsWith(".")) {
            dns = dns.substring(0, dns.length() - 1);
        }
        if (dns.isEmpty() || dns.length() > 253 || !dns.matches("[A-Za-z0-9.-]+") || dns.startsWith("-") || dns.contains("..")) {
            return null;
        }
        return dns;
    }

    /** `tailscale serve status --json` 是否确认 HTTPS 反代到本机 8801 */
    static boolean serveJsonExposesHttps(String serveJson) {
        if (serveJson == null || serveJson.isBlank()) {
            return false;
        }
        try {
            JsonNode root = OM.readTree(serveJson);
            if (!hasHttpsPort(root.path("TCP"))) {
                return false;
            }
            return webProxiesLocalPort(root.path("Web"));
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean hasHttpsPort(JsonNode tcp) {
        if (tcp == null || !tcp.isObject()) {
            return false;
        }
        Iterator<Map.Entry<String, JsonNode>> it = tcp.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            if (e.getValue() != null && e.getValue().path("HTTPS").asBoolean(false)) {
                return true;
            }
        }
        return false;
    }

    private static boolean webProxiesLocalPort(JsonNode web) {
        if (web == null || !web.isObject()) {
            return false;
        }
        Iterator<Map.Entry<String, JsonNode>> it = web.fields();
        while (it.hasNext()) {
            JsonNode handlers = it.next().getValue().path("Handlers");
            if (handlers.isObject() && proxyContainsLocalPort(handlers)) {
                return true;
            }
        }
        return false;
    }

    private static boolean proxyContainsLocalPort(JsonNode handlers) {
        Iterator<Map.Entry<String, JsonNode>> it = handlers.fields();
        while (it.hasNext()) {
            String proxy = it.next().getValue().path("Proxy").asText("");
            if (proxy.contains(LOCAL_PROXY_PORT)) {
                return true;
            }
        }
        return false;
    }

    /** `tailscale serve status` 文本兜底：同时出现 https:// 与 8801 代理行 */
    static boolean serveTextExposesHttps(String serveText) {
        if (serveText == null || serveText.isBlank()) {
            return false;
        }
        String lower = serveText.toLowerCase();
        return lower.contains("https://") && lower.contains(LOCAL_PROXY_PORT);
    }

    /** 组合解析：返回 https://<DNSName> 或 null（serve 未暴露 HTTPS / 未在线都算未配置） */
    static String detectUrl(String statusJson, String serveJson, String serveText) {
        String dns = parseOnlineDnsName(statusJson);
        if (dns == null) {
            return null;
        }
        if (!serveJsonExposesHttps(serveJson) && !serveTextExposesHttps(serveText)) {
            return null;
        }
        return "https://" + dns;
    }
}
