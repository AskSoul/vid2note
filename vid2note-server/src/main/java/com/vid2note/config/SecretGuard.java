package com.vid2note.config;

import org.springframework.stereotype.Component;

/**
 * 启动守卫：检测到源码自带的 dev 默认密钥/内部 token 即拒绝启动。
 * compose 部署用 ${VAR:?} 强制必填没问题；绕过 compose 直跑 jar 时若漏配环境变量，
 * 旧实现会静默使用已知默认值——JWT 可离线伪造任意用户、文件签名 URL 可下载全部用户文件、
 * AES 密文（LLM/平台 Cookie）可解。这里宁可启动失败也不带默认密钥上线。
 */
@Component
public class SecretGuard {

    public SecretGuard(AppProperties props) {
        check(props.getJwt().getSecret(), "VID2NOTE_JWT_SECRET",
                "dev-only-jwt-secret-change-me-0123456789");
        check(props.getMasterKey(), "VID2NOTE_MASTER_KEY",
                "dev-only-master-key-change-me");
        check(props.getPipeline().getInternalToken(), "VID2NOTE_INTERNAL_TOKEN",
                "dev-internal-token", "change-me-internal");
    }

    private void check(String actual, String env, String... devDefaults) {
        if (actual == null || actual.isBlank()) {
            throw new IllegalStateException("安全密钥未配置：" + env + "（必须显式设置环境变量后才能启动）");
        }
        for (String dev : devDefaults) {
            if (dev.equals(actual)) {
                throw new IllegalStateException(env + " 仍为源码自带的开发默认值，拒绝启动（请设置真实密钥）");
            }
        }
    }
}
