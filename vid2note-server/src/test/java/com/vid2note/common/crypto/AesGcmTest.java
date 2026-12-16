package com.vid2note.common.crypto;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AesGcmTest {

    private static final byte[] KEY = AesGcm.normalizeKey("unit-test-master-key");

    @Test
    void roundtrip() {
        String plain = "sk-abcdef123456中文密钥";
        String enc = AesGcm.encryptToBase64(KEY, plain);
        assertNotEquals(plain, enc);
        assertEquals(plain, AesGcm.decryptFromBase64(KEY, enc));
    }

    @Test
    void ivIsRandomSoCiphertextDiffers() {
        String enc1 = AesGcm.encryptToBase64(KEY, "same");
        String enc2 = AesGcm.encryptToBase64(KEY, "same");
        assertNotEquals(enc1, enc2);
        assertEquals("same", AesGcm.decryptFromBase64(KEY, enc1));
        assertEquals("same", AesGcm.decryptFromBase64(KEY, enc2));
    }

    @Test
    void wrongKeyFails() {
        byte[] other = AesGcm.normalizeKey("another-key-entirely");
        String enc = AesGcm.encryptToBase64(KEY, "secret");
        assertThrows(IllegalStateException.class, () -> AesGcm.decryptFromBase64(other, enc));
    }

    @Test
    void tamperedCiphertextFails() {
        String enc = AesGcm.encryptToBase64(KEY, "secret");
        byte[] raw = Base64.getDecoder().decode(enc);
        raw[raw.length - 1] ^= 0x01;
        String tampered = Base64.getEncoder().encodeToString(raw);
        assertThrows(Exception.class, () -> AesGcm.decryptFromBase64(KEY, tampered));
    }

    @Test
    void normalizeKeyAcceptsBase64AndHexAndFallsBackToSha256() {
        byte[] raw = new byte[32];
        for (int i = 0; i < 32; i++) {
            raw[i] = (byte) i;
        }
        assertArrayEquals(raw, AesGcm.normalizeKey(Base64.getEncoder().encodeToString(raw)));
        StringBuilder hex = new StringBuilder();
        for (byte b : raw) {
            hex.append("%02x".formatted(b));
        }
        assertArrayEquals(raw, AesGcm.normalizeKey(hex.toString()));
        assertEquals(32, AesGcm.normalizeKey("any-string").length);
        assertTrue(AesGcm.normalizeKey("a").length == 32);
    }
}
