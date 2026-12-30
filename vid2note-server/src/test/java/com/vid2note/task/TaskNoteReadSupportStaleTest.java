package com.vid2note.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 2026-12-28 过期指纹与导图失败原因：note 读取时的 summaryStale / mapStale / mapError 判定。 */
class TaskNoteReadSupportStaleTest {

    private final ObjectMapper om = new ObjectMapper();

    @TempDir
    Path dir;

    private TaskNoteReadSupport.SummaryData read() {
        return TaskNoteReadSupport.readSummary(om, dir.resolve("summary.md").toString(),
                dir.resolve("map.json").toString(), dir.resolve("cues.json").toString(), 1L);
    }

    @Test
    void freshSummaryAndMapAreNotStale() throws Exception {
        Files.writeString(dir.resolve("cues.json"), "cues-v1");
        Files.writeString(dir.resolve("summary.md"), "summary-v1");
        ArtifactMetaSupport.writeSummaryMeta(dir, dir.resolve("cues.json").toString());
        String sumRev = ContentRevision.of("summary-v1");
        Files.writeString(dir.resolve("map.json"),
                "{\"content\":\"根\",\"children\":[{\"content\":\"分支\"}],\"source\":\"llm\",\"sourceSummaryRevision\":\"" + sumRev + "\"}");
        TaskNoteReadSupport.SummaryData d = read();
        assertFalse(d.summaryStale());
        assertFalse(d.mapStale());
        assertNull(d.mapError());
        assertNotNull(d.mapTree());
    }

    @Test
    void cuesChangedMakesSummaryAndMapStale() throws Exception {
        Files.writeString(dir.resolve("cues.json"), "cues-v1");
        Files.writeString(dir.resolve("summary.md"), "summary-v1");
        ArtifactMetaSupport.writeSummaryMeta(dir, dir.resolve("cues.json").toString());
        Files.writeString(dir.resolve("map.json"),
                "{\"content\":\"根\",\"children\":[],\"sourceSummaryRevision\":\"" + ContentRevision.of("summary-v1") + "\"}");
        Files.writeString(dir.resolve("cues.json"), "cues-v2");
        TaskNoteReadSupport.SummaryData d = read();
        assertTrue(d.summaryStale());
        assertTrue(d.mapStale());
    }

    @Test
    void summaryEditedMakesMapStale() throws Exception {
        Files.writeString(dir.resolve("cues.json"), "cues-v1");
        Files.writeString(dir.resolve("summary.md"), "summary-v2");
        ArtifactMetaSupport.writeSummaryMeta(dir, dir.resolve("cues.json").toString());
        Files.writeString(dir.resolve("map.json"),
                "{\"content\":\"根\",\"children\":[],\"sourceSummaryRevision\":\"" + ContentRevision.of("summary-v1") + "\"}");
        TaskNoteReadSupport.SummaryData d = read();
        assertFalse(d.summaryStale());
        assertTrue(d.mapStale());
    }

    @Test
    void legacyTaskWithoutFingerprintsDoesNotFalseAlarm() throws Exception {
        Files.writeString(dir.resolve("cues.json"), "cues-v1");
        Files.writeString(dir.resolve("summary.md"), "summary-v1");
        Files.writeString(dir.resolve("map.json"), "{\"content\":\"根\",\"children\":[]}");
        TaskNoteReadSupport.SummaryData d = read();
        assertFalse(d.summaryStale());
        assertFalse(d.mapStale());
        assertNotNull(d.mapTree());
    }

    @Test
    void legacyMapWithEditedSummaryMetaBecomesStale() throws Exception {
        Files.writeString(dir.resolve("cues.json"), "cues-v1");
        Files.writeString(dir.resolve("summary.md"), "summary-v1");
        Files.writeString(dir.resolve("map.json"), "{\"content\":\"根\",\"children\":[]}");
        ArtifactMetaSupport.writeSummaryMeta(dir, dir.resolve("cues.json").toString());
        TaskNoteReadSupport.SummaryData d = read();
        assertFalse(d.summaryStale());
        assertTrue(d.mapStale());
    }

    @Test
    void newMapWithCuesRevIsNotStaleAfterSummaryEdited() throws Exception {
        Files.writeString(dir.resolve("cues.json"), "cues-v1");
        Files.writeString(dir.resolve("summary.md"), "summary-v1");
        ArtifactMetaSupport.writeSummaryMeta(dir, dir.resolve("cues.json").toString());
        String cuesRev = ContentRevision.of("cues-v1");
        Files.writeString(dir.resolve("map.json"),
                "{\"content\":\"根\",\"children\":[{\"content\":\"分支\"}],\"source\":\"llm\",\"sourceCuesRev\":\"" + cuesRev + "\"}");
        // 编辑总结：summary 变化且 meta 保留 cues 指纹；新导图比 cues 指纹 → 不过期
        Files.writeString(dir.resolve("summary.md"), "summary-v2");
        TaskNoteReadSupport.SummaryData d = read();
        assertFalse(d.summaryStale());
        assertFalse(d.mapStale(), "新导图（sourceCuesRev）不再因编辑总结过期");
    }

    @Test
    void newMapWithCuesRevBecomesStaleWhenCuesChanged() throws Exception {
        Files.writeString(dir.resolve("cues.json"), "cues-v1");
        Files.writeString(dir.resolve("summary.md"), "summary-v1");
        ArtifactMetaSupport.writeSummaryMeta(dir, dir.resolve("cues.json").toString());
        String cuesRev = ContentRevision.of("cues-v1");
        Files.writeString(dir.resolve("map.json"),
                "{\"content\":\"根\",\"children\":[],\"source\":\"llm\",\"sourceCuesRev\":\"" + cuesRev + "\"}");
        Files.writeString(dir.resolve("cues.json"), "cues-v2");
        TaskNoteReadSupport.SummaryData d = read();
        assertTrue(d.summaryStale());
        assertTrue(d.mapStale());
    }

    @Test
    void newMapWithCuesRevStaleByCuesEvenWhenSummaryMissing() throws Exception {
        Files.writeString(dir.resolve("cues.json"), "cues-v1");
        String cuesRev = ContentRevision.of("cues-v1");
        Files.writeString(dir.resolve("map.json"),
                "{\"content\":\"根\",\"children\":[],\"source\":\"llm\",\"sourceCuesRev\":\"" + cuesRev + "\"}");
        Files.writeString(dir.resolve("cues.json"), "cues-v2");
        TaskNoteReadSupport.SummaryData d = read();
        assertNull(d.summaryMd());
        assertTrue(d.mapStale(), "新导图只看文稿指纹，总结缺失不影响");
    }

    @Test
    void missingSummaryDoesNotMarkMapStale() throws Exception {
        // 总结重构失败已删 summary.md（历史快照仍在）：旧导图不应提示「基于旧内容生成」过期
        Files.writeString(dir.resolve("cues.json"), "cues-v1");
        ArtifactMetaSupport.writeSummaryMeta(dir, dir.resolve("cues.json").toString());
        Files.writeString(dir.resolve("map.json"),
                "{\"content\":\"根\",\"children\":[],\"sourceSummaryRevision\":\"" + ContentRevision.of("summary-v1") + "\"}");
        Files.writeString(dir.resolve("cues.json"), "cues-v2");
        TaskNoteReadSupport.SummaryData d = read();
        assertNull(d.summaryMd());
        assertNotNull(d.mapTree());
        assertFalse(d.summaryStale());
        assertFalse(d.mapStale());
    }

    @Test
    void missingMapSurfacesMapError() throws Exception {
        Files.writeString(dir.resolve("cues.json"), "cues-v1");
        Files.writeString(dir.resolve("summary.md"), "summary-v1");
        ArtifactMetaSupport.writeMapError(dir, "LLM HTTP 500");
        TaskNoteReadSupport.SummaryData d = read();
        assertNull(d.mapTree());
        assertEquals("LLM HTTP 500", d.mapError());
        assertFalse(d.mapStale());
    }

    @Test
    void summaryRunInfoReadFromMetaAndLegacyMissingIsNull() throws Exception {
        Files.writeString(dir.resolve("cues.json"), "cues-v1");
        Files.writeString(dir.resolve("summary.md"), "summary-v1");
        ArtifactMetaSupport.writeSummaryMeta(dir, dir.resolve("cues.json").toString(), "chunked", "context_length");
        TaskNoteReadSupport.SummaryData d = read();
        assertEquals("chunked", d.summaryMode());
        assertEquals("context_length", d.summaryFallbackReason());

        ArtifactMetaSupport.writeSummaryMeta(dir, dir.resolve("cues.json").toString());
        Files.delete(dir.resolve(ArtifactMetaSupport.SUMMARY_META_FILE));
        TaskNoteReadSupport.SummaryData legacy = read();
        assertNull(legacy.summaryMode());
        assertNull(legacy.summaryFallbackReason());
    }
}
