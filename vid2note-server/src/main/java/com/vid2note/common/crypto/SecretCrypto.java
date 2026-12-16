package com.vid2note.common.crypto;

import com.vid2note.config.AppProperties;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * 敏感字段加解密统一入口（API Key / Cookie）：AES-256-GCM 加密落库，读取只回尾 4 位掩码。
 */
@Component
public class SecretCrypto {

    private final byte[] masterKey;

    public SecretCrypto(AppProperties props) {
        this.masterKey = AesGcm.normalizeKey(props.getMasterKey());
    }

    public byte[] encrypt(String plain) {
        return AesGcm.encryptToBase64(masterKey, plain).getBytes(StandardCharsets.UTF_8);
    }

    public String decrypt(byte[] enc) {
        if (enc == null) {
            return null;
        }
        return AesGcm.decryptFromBase64(masterKey, new String(enc, StandardCharsets.UTF_8));
    }

    /** 尾 4 位掩码；解密失败时给出可识别的占位（密钥轮换等） */
    public String mask(byte[] enc) {
        if (enc == null) {
            return null;
        }
        try {
            String key = decrypt(enc);
            return "••••" + key.substring(Math.max(0, key.length() - 4));
        } catch (Exception e) {
            return "••••（解密失败）";
        }
    }
}
