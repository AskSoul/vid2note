package com.vid2note.task;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 2026-12-28 过期指纹旁路文件与导图失败原因读写。 */
class ArtifactMetaSupportTest {

    @TempDir
    Path dir;

    @Test
    void summaryMetaRecordsCuesRevision() throws Exception {
        Path cues = dir.resolve("cues.json");
        Files.writeString(cues, "[{\"s\":0,\"e\":1,\"t\":\"你好\"}]");
        ArtifactMetaSupport.writeSummaryMeta(dir, cues.toString());
        String rev = ArtifactMetaSupport.readSummarySourceRev(dir);
        assertEquals(ContentRevision.of(Files.readString(cues)), rev);
        // 文稿变化后指纹不匹配（由调用方比较得出过期）
        Files.writeString(cues, "[{\"s\":0,\"e\":1,\"t\":\"你好呀\"}]");
        assertNotEquals(ContentRevision.of(Files.readString(cues)), ArtifactMetaSupport.readSummarySourceRev(dir));
    }

    @Test
    void summaryMetaMissingOrNoCuesReturnsNull() {
        assertNull(ArtifactMetaSupport.readSummarySourceRev(dir));
        ArtifactMetaSupport.writeSummaryMeta(dir, dir.resolve("missing-cues.json").toString());
        assertNull(ArtifactMetaSupport.readSummarySourceRev(dir));
    }

    @Test
    void mapErrorWriteReadClear() {
        assertNull(ArtifactMetaSupport.readMapError(dir));
        ArtifactMetaSupport.writeMapError(dir, "LLM HTTP 500");
        assertEquals("LLM HTTP 500", ArtifactMetaSupport.readMapError(dir));
        ArtifactMetaSupport.clearMapError(dir);
        assertNull(ArtifactMetaSupport.readMapError(dir));
    }

    @Test
    void summaryStaleAndMapStaleSemantics() throws Exception {
        Path cues = dir.resolve("cues.json");
        Files.writeString(cues, "v1");
        ArtifactMetaSupport.writeSummaryMeta(dir, cues.toString());
        assertEquals(ContentRevision.of("v1"), ArtifactMetaSupport.readSummarySourceRev(dir));
        assertNotNull(ContentRevision.of(""));
    }

    @Test
    void summaryRunInfoWriteRead() throws Exception {
        Path cues = dir.resolve("cues.json");
        Files.writeString(cues, "c1");
        ArtifactMetaSupport.writeSummaryMeta(dir, cues.toString(), "full", null);
        ArtifactMetaSupport.SummaryRunInfo full = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("full", full.summaryMode());
        assertNull(full.fallbackReason());

        ArtifactMetaSupport.writeSummaryMeta(dir, cues.toString(), "chunked", "context_length");
        ArtifactMetaSupport.SummaryRunInfo fallback = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("chunked", fallback.summaryMode());
        assertEquals("context_length", fallback.fallbackReason());
        assertNull(ArtifactMetaSupport.readSummaryRunInfo(null).summaryMode());
    }

    @Test
    void legacyWriteKeepsRunInfoWhenAbsentAndManualEditPreservesIt() throws Exception {
        Path cues = dir.resolve("cues.json");
        Files.writeString(cues, "v1");
        ArtifactMetaSupport.writeSummaryMeta(dir, cues.toString());
        assertNull(ArtifactMetaSupport.readSummaryRunInfo(dir).summaryMode());

        ArtifactMetaSupport.writeSummaryMeta(dir, cues.toString(), "chunked", "truncated");
        Files.writeString(cues, "v2");
        ArtifactMetaSupport.writeSummaryMeta(dir, cues.toString());
        assertEquals(ContentRevision.of("v2"), ArtifactMetaSupport.readSummarySourceRev(dir));
        ArtifactMetaSupport.SummaryRunInfo info = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("chunked", info.summaryMode());
        assertEquals("truncated", info.fallbackReason());
    }
}
