package com.vid2note.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B 站付费课程（cheese）链接识别（2026-11-12） */
class BilibiliClientTest {

    @Test
    void cheeseSeasonUrlDetected() {
        assertTrue(BilibiliClient.isCheeseSeason("https://www.bilibili.com/cheese/play/ss7344?bsource=link_copy"));
        assertTrue(BilibiliClient.isCheeseSeason("https://www.bilibili.com/cheese/play/ss7344"));
    }

    @Test
    void cheeseEpisodeUrlNotSeason() {
        assertFalse(BilibiliClient.isCheeseSeason("https://www.bilibili.com/cheese/play/ep279596"));
        assertTrue(BilibiliClient.isCheeseEpisode("https://www.bilibili.com/cheese/play/ep279596"));
    }

    @Test
    void ordinaryVideoUrlsUntouched() {
        assertFalse(BilibiliClient.isCheeseSeason("https://www.bilibili.com/video/BV1xx411c7mD?p=2"));
        assertFalse(BilibiliClient.isCheeseEpisode("https://www.bilibili.com/video/BV1xx411c7mD"));
        assertFalse(BilibiliClient.isCheeseSeason(null));
        assertFalse(BilibiliClient.isCheeseEpisode(null));
    }
}
