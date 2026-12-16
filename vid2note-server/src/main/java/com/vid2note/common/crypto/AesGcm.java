package com.vid2note.common.crypto;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * AES-256-GCM 加解密（F10.2：LLM API Key / 平台 Cookie 加密落库）
 * 密文格式：base64(iv[12] || ciphertext+tag)
 */
public final class AesGcm {

    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private AesGcm() {
    }

    /**
     * 主密钥归一化：base64(32B) 或 hex(64位) 直接使用；任意字符串 SHA-256 派生 32 字节。
     */
    public static byte[] normalizeKey(String masterKey) {
        if (masterKey == null || masterKey.isBlank()) {
            throw new IllegalStateException("VID2NOTE_MASTER_KEY 未配置");
        }
        try {
            byte[] b64 = Base64.getDecoder().decode(masterKey.trim());
            if (b64.length == 32) {
                return b64;
            }
        } catch (IllegalArgumentException ignored) {
            // 不是 base64
        }
        String hex = masterKey.trim().toLowerCase();
        if (hex.length() == 64 && hex.matches("[0-9a-f]+")) {
            byte[] out = new byte[32];
            for (int i = 0; i < 32; i++) {
                out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(masterKey.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("主密钥归一化失败", e);
        }
    }

    public static String encryptToBase64(byte[] key, String plain) {
        try {
            byte[] iv = new byte[IV_LEN];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[IV_LEN + ct.length];
            System.arraycopy(iv, 0, out, 0, IV_LEN);
            System.arraycopy(ct, 0, out, IV_LEN, ct.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("加密失败", e);
        }
    }

    public static String decryptFromBase64(byte[] key, String encoded) {
        try {
            byte[] all = Base64.getDecoder().decode(encoded);
            byte[] iv = Arrays.copyOfRange(all, 0, IV_LEN);
            byte[] ct = Arrays.copyOfRange(all, IV_LEN, all.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("解密失败（主密钥是否变更？）", e);
        }
    }
}
