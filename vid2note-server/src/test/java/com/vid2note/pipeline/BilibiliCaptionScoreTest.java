package com.vid2note.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B 站字幕轨语言偏好打分（2026-11-16 B 站英文素材选轨修复） */
class BilibiliCaptionScoreTest {

    private static final String[] TRACKS = { "ai-zh", "ai-en", "zh-Hans", "en-US", "zh", "en", "ko" };

    @Test
    void auto偏好维持原顺序zh优先() {
        // bias=null：zh > en > 其他，AI 字幕降权（个人任务零回归）；zh/zh-Hans 同分取先到（都是中文轨语义等价）
        String best = null;
        double bestScore = Double.MAX_VALUE;
        for (String t : TRACKS) {
            Double s = BilibiliClient.captionScore(t, null);
            if (s != null && s < bestScore) {
                bestScore = s;
                best = t;
            }
        }
        assertTrue(best != null && best.contains("zh"));
    }

    @Test
    void auto偏好分值口径不变() {
        // 逐值断言防止顺序漂移：zh=0、en=0.5、ko=1、ai-zh=2、ai-en=2.5（AI 全轨 +2）
        assertEquals(0.0, BilibiliClient.captionScore("zh", null));
        assertEquals(0.5, BilibiliClient.captionScore("en", null));
        assertEquals(1.0, BilibiliClient.captionScore("ko", null));
        assertEquals(2.0, BilibiliClient.captionScore("ai-zh", null));
        assertEquals(3.0, BilibiliClient.captionScore("ai-en", null)); // ai-en 不以 en 开头→「其他」+1（现状口径保持，零回归）
    }

    @Test
    void en偏好人工en优于AIen() {
        // bias=en：人工 en 0 < AI en 2
        assertEquals(0.0, BilibiliClient.captionScore("en-US", "en"));
        assertEquals(2.0, BilibiliClient.captionScore("ai-en", "en"));
        String best = null;
        double bestScore = Double.MAX_VALUE;
        for (String t : TRACKS) {
            Double s = BilibiliClient.captionScore(t, "en");
            if (s != null && s < bestScore) {
                bestScore = s;
                best = t;
            }
        }
        assertEquals("en-US", best);
        // 分值：人工 en=0 优于 AI en=2
    }

    @Test
    void en偏好非en轨全部排除() {
        // 绝不用 zh 轨当英文原文：zh/ai-zh/ko 在 en 偏好下为 null
        assertNull(BilibiliClient.captionScore("zh", "en"));
        assertNull(BilibiliClient.captionScore("ai-zh", "en"));
        assertNull(BilibiliClient.captionScore("ko", "en"));
    }

    @Test
    void en偏好无en轨时bestLang为null() {
        // 只有 zh 轨 → bias=en 无可用轨 → 调用方走语音转写
        String best = null;
        for (String t : new String[]{ "ai-zh", "zh-Hans", "zh" }) {
            Double s = BilibiliClient.captionScore(t, "en");
            if (s != null && (best == null || s < Double.MAX_VALUE)) {
                best = t;
            }
        }
        assertNull(best);
    }

    @Test
    void 多轨并存en偏好选人工en() {
        // 真实事故场景：英文语音视频带 ai-zh + zh 轨（988350），en 偏好下无 en 轨 → null
        assertEquals(null, pickBest(new String[]{ "ai-zh", "zh-Hans" }, "en"));
        assertEquals("en", pickBest(new String[]{ "ai-zh", "zh", "en" }, "en"));
        assertEquals("ai-en", pickBest(new String[]{ "ai-zh", "ai-en" }, "en"));
        assertEquals(2.0, BilibiliClient.captionScore("ai-en", "en"));
    }

    private static String pickBest(String[] tracks, String bias) {
        String best = null;
        double bestScore = Double.MAX_VALUE;
        for (String t : tracks) {
            Double s = BilibiliClient.captionScore(t, bias);
            if (s != null && s < bestScore) {
                bestScore = s;
                best = t;
            }
        }
        return best;
    }
}
