package com.vid2note.pipeline;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 文稿按行切分（2026-12-28）：整行入段、不切断时间戳、段大小与重叠行、时间标签提取、超长行兜底。 */
class TranscriptChunkerTest {

    @Test
    void 空输入返回空列表_单行与多行正常切分() {
        assertTrue(TranscriptChunker.split(null, 100, 2).isEmpty());
        assertTrue(TranscriptChunker.split("   \n ", 100, 2).isEmpty());

        List<TranscriptChunker.Chunk> single = TranscriptChunker.split("[00:01] 只有一句\n", 100, 2);
        assertEquals(1, single.size());
        assertEquals(1, single.get(0).index());
        assertEquals(1, single.get(0).total());
        assertEquals("[00:01] 只有一句", single.get(0).text());

        List<TranscriptChunker.Chunk> multi = TranscriptChunker.split("[00:01] 一\n[00:02] 二\n", 100, 2);
        assertEquals(1, multi.size());
        assertEquals("[00:01] 一\n[00:02] 二", multi.get(0).text());
    }

    @Test
    void 按行切分不切断整行与时间戳() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            lines.add(String.format("[%02d:%02d] 第%d句内容", i / 60, i, i + 1));
        }
        String transcript = String.join("\n", lines) + "\n";
        List<TranscriptChunker.Chunk> chunks = TranscriptChunker.split(transcript, 40, 2);
        assertTrue(chunks.size() > 1, "应当切成多段");
        for (TranscriptChunker.Chunk chunk : chunks) {
            for (String line : chunk.text().split("\n")) {
                assertTrue(lines.contains(line), "行必须完整无损: " + line);
                assertTrue(line.matches("^\\[\\d{2}:\\d{2}] 第\\d+句内容$"), line);
            }
        }
        // 全部行均被覆盖且顺序一致
        List<String> covered = new ArrayList<>();
        for (TranscriptChunker.Chunk chunk : chunks) {
            for (String line : chunk.text().split("\n")) {
                if (covered.isEmpty() || !covered.get(covered.size() - 1).equals(line)) {
                    covered.add(line);
                }
            }
        }
        assertEquals(lines, covered);
    }

    @Test
    void 段大小受限且相邻段重叠配置行数() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            lines.add("[00:0" + i + "] aa");
        }
        String transcript = String.join("\n", lines);
        List<TranscriptChunker.Chunk> chunks = TranscriptChunker.split(transcript, 50, 2);
        assertEquals(3, chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            TranscriptChunker.Chunk c = chunks.get(i);
            assertEquals(i + 1, c.index());
            assertEquals(chunks.size(), c.total());
            assertTrue(c.text().length() <= 50, "段长度应尽量不超限: " + c.text().length());
        }
        List<String> prev = List.of(chunks.get(0).text().split("\n"));
        List<String> next = List.of(chunks.get(1).text().split("\n"));
        assertEquals(prev.get(prev.size() - 2), next.get(0));
        assertEquals(prev.get(prev.size() - 1), next.get(1));
    }

    @Test
    void 重叠行数为0时不重叠() {
        String transcript = "[00:00] aaaa\n[00:01] bbbb\n[00:02] cccc";
        List<TranscriptChunker.Chunk> chunks = TranscriptChunker.split(transcript, 15, 0);
        assertEquals(3, chunks.size());
        assertEquals("[00:00] aaaa", chunks.get(0).text());
        assertEquals("[00:01] bbbb", chunks.get(1).text());
        assertEquals("[00:02] cccc", chunks.get(2).text());
    }

    @Test
    void 提取段首段末时间标签且无标签为空串() {
        String transcript = "[00:00] 开场\n[00:10] 内容\n[12:34] 中段\n[1:02:03] 结尾";
        List<TranscriptChunker.Chunk> chunks = TranscriptChunker.split(transcript, 1000, 2);
        assertEquals(1, chunks.size());
        assertEquals("00:00", chunks.get(0).startLabel());
        assertEquals("1:02:03", chunks.get(0).endLabel());

        List<TranscriptChunker.Chunk> multi = TranscriptChunker.split(transcript, 30, 0);
        assertEquals("00:00", multi.get(0).startLabel());
        assertEquals("00:10", multi.get(0).endLabel());
        assertEquals("12:34", multi.get(1).startLabel());

        List<TranscriptChunker.Chunk> noLabel = TranscriptChunker.split("无时间行一\n无时间行二", 100, 1);
        assertEquals("", noLabel.get(0).startLabel());
        assertEquals("", noLabel.get(0).endLabel());
    }

    @Test
    void 单行超长整行成段不硬切() {
        String longLine = "[00:00] " + "长".repeat(120);
        String transcript = "[00:00] 前\n" + longLine + "\n[00:05] 后";
        List<TranscriptChunker.Chunk> chunks = TranscriptChunker.split(transcript, 20, 1);
        assertTrue(chunks.stream().anyMatch(c -> c.text().equals(longLine)), "超长行应整行保留");
        assertTrue(chunks.stream().anyMatch(c -> c.text().contains("[00:05] 后")));
    }
}
