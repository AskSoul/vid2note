package com.vid2note.file;

import com.vid2note.common.util.SrtUtil;
import com.vid2note.config.AppProperties;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Optional;

/**
 * 短期签名 URL（技术文档 §5.6：视频地址防未授权直链）。
 * token = base64url("userId|taskId|filename|exp") + "." + base64url(HMAC-SHA256)
 * 签发即授权：只有任务属主能拿到 URL；文件接口凭签名放行（含 userId 定位目录）。
 */
@Service
public class SignedUrlService {

    private static final long DEFAULT_TTL_SECONDS = 6 * 3600L;
    /** exp 网格（2026-11-13 封面/媒体缓存优化）：exp 向上对齐 1h 边界——同一文件 1 小时内 URL 稳定
     *  （浏览器缓存键不失效，素材库/播放器媒体跨页面命中缓存），TTL 恒 5~6h 与原固定 6h 口径等价 */
    private static final long EXP_GRID_SECONDS = 3600L;

    private final byte[] key;

    public SignedUrlService(AppProperties props) {
        try {
            this.key = MessageDigest.getInstance("SHA-256")
                    .digest((props.getJwt().getSecret() + ":files").getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public String sign(long userId, long taskId, String filename) {
        long now = System.currentTimeMillis() / 1000;
        long exp = (now / EXP_GRID_SECONDS + DEFAULT_TTL_SECONDS / EXP_GRID_SECONDS) * EXP_GRID_SECONDS;
        String payload = userId + "|" + taskId + "|" + filename + "|" + exp;
        String p64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return p64 + "." + hmac(p64);
    }

    public String url(long userId, long taskId, String filename) {
        return "/api/files/" + taskId + "/" + SrtUtil.urlEncode(filename) + "?token=" + sign(userId, taskId, filename);
    }

    /** 校验签名与有效期；通过返回 userId，失败返回 empty */
    public Optional<Long> verify(String token, long taskId, String filename) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        int dot = token.lastIndexOf('.');
        if (dot <= 0) {
            return Optional.empty();
        }
        String p64 = token.substring(0, dot);
        String sig = token.substring(dot + 1);
        if (!MessageDigest.isEqual(hmac(p64).getBytes(StandardCharsets.UTF_8), sig.getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }
        try {
            String payload = new String(Base64.getUrlDecoder().decode(p64), StandardCharsets.UTF_8);
            String[] parts = payload.split("\\|", 4);
            if (parts.length != 4) {
                return Optional.empty();
            }
            long uid = Long.parseLong(parts[0]);
            if (Long.parseLong(parts[1]) != taskId || !parts[2].equals(filename)) {
                return Optional.empty();
            }
            if (Long.parseLong(parts[3]) <= System.currentTimeMillis() / 1000) {
                return Optional.empty();
            }
            return Optional.of(uid);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private String hmac(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
