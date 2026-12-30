package com.vid2note.user;

import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.List;

/**
 * 局域网可达性/证书匹配判定纯函数（2026-12-26）：
 * 供 LanStatusService 在「手机连接」弹窗打开时校验当前二维码 IP 是否可达、证书 SAN 是否覆盖该 IP。
 */
final class LanStatusSupport {

    private static final int SAN_IP = 7;

    private LanStatusSupport() {
    }

    /** 只允许 RFC1918 私有 IPv4（防止接口被当作任意主机/端口探针） */
    static boolean isPrivateIpv4(String ip) {
        if (ip == null) {
            return false;
        }
        String s = ip.trim();
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        int[] v = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3 || !p.chars().allMatch(Character::isDigit)) {
                return false;
            }
            int n = Integer.parseInt(p);
            if (n < 0 || n > 255) {
                return false;
            }
            v[i] = n;
        }
        if (v[0] == 10) {
            return true;
        }
        if (v[0] == 172 && v[1] >= 16 && v[1] <= 31) {
            return true;
        }
        return v[0] == 192 && v[1] == 168;
    }

    /** 证书是否在有效期内且 SAN 包含该 IP（IPAddress 类型 SAN） */
    static boolean certCoversIp(X509Certificate cert, String ip) {
        if (cert == null || ip == null || ip.isBlank()) {
            return false;
        }
        String want = ip.trim();
        try {
            cert.checkValidity();
        } catch (Exception e) {
            return false;
        }
        try {
            Collection<List<?>> sans = cert.getSubjectAlternativeNames();
            if (sans == null) {
                return false;
            }
            for (List<?> entry : sans) {
                if (entry == null || entry.size() < 2) {
                    continue;
                }
                Object type = entry.get(0);
                Object value = entry.get(1);
                if (type instanceof Integer && (Integer) type == SAN_IP && value != null
                        && want.equals(String.valueOf(value).trim())) {
                    return true;
                }
            }
        } catch (CertificateParsingException e) {
            return false;
        }
        return false;
    }
}
