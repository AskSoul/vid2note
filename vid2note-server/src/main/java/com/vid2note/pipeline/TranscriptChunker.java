package com.vid2note.pipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文稿分段器（2026-12-28）：按 cue 行边界整行切段，不切断行首 [mm:ss] / [h:mm:ss] 时间戳与说话人前缀；
 * 相邻段重叠最后 overlapLines 行（默认 2 行），避免段边界丢上下文；单行本身超限时整行成段（不硬切）。
 */
public final class TranscriptChunker {

    private TranscriptChunker() {
    }

    /** 分段结果：index 从 1 开始；startLabel/endLabel 取段首/段末行行首时间标签，无则空串 */
    public record Chunk(String text, int index, int total, String startLabel, String endLabel) {
    }

    private static final Pattern LINE_TS = Pattern.compile("^\\[([0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)]");

    /**
     * 按行切分文稿。
     *
     * @param transcript 带行首时间戳的文稿（每句一行）
     * @param maxChars   每段目标上限（字符数，含行间换行）；单行本身超限时允许该行独占一段
     * @param overlapLines 相邻段重叠行数（0=不重叠）
     */
    public static List<Chunk> split(String transcript, int maxChars, int overlapLines) {
        if (transcript == null || transcript.isBlank()) {
            return List.of();
        }
        String normalized = transcript.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = splitLines(normalized);
        if (lines.isEmpty()) {
            return List.of();
        }
        int limit = Math.max(1, maxChars);
        int overlap = Math.max(0, overlapLines);
        List<int[]> ranges = new ArrayList<>();
        int start = 0;
        while (start < lines.size()) {
            int end = start;
            int len = 0;
            while (end < lines.size()) {
                int lineLen = lines.get(end).length();
                int candidate = end == start ? lineLen : len + 1 + lineLen;
                if (end > start && candidate > limit) {
                    break;
                }
                len = candidate;
                end++;
            }
            ranges.add(new int[]{start, end});
            if (end >= lines.size()) {
                break;
            }
            int nextStart = end - overlap;
            if (nextStart <= start) {
                nextStart = start + 1;
            }
            start = nextStart;
        }
        List<Chunk> chunks = new ArrayList<>(ranges.size());
        for (int i = 0; i < ranges.size(); i++) {
            int from = ranges.get(i)[0];
            int to = ranges.get(i)[1];
            String text = String.join("\n", lines.subList(from, to));
            chunks.add(new Chunk(text, i + 1, ranges.size(),
                    labelOf(lines.get(from)), labelOf(lines.get(to - 1))));
        }
        return chunks;
    }

    private static List<String> splitLines(String text) {
        String[] raw = text.split("\n", -1);
        int end = raw.length;
        // 去掉 buildTranscript 末尾换行产生的空尾行
        while (end > 0 && raw[end - 1].isEmpty()) {
            end--;
        }
        List<String> lines = new ArrayList<>(end);
        for (int i = 0; i < end; i++) {
            lines.add(raw[i]);
        }
        return lines;
    }

    private static String labelOf(String line) {
        Matcher m = LINE_TS.matcher(line);
        return m.find() ? m.group(1) : "";
    }
}
