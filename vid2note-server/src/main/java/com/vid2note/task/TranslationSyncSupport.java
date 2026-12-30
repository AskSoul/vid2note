package com.vid2note.task;

import java.util.ArrayList;
import java.util.List;

/**
 * 总结原文/译文 Markdown 块级拆分与指纹（2026-12-29 #105 增量同步）：
 * 按空行拆分块，代码围栏内不拆；标题行独立成块（标题与其后正文分开，便于只翻译被修改的块）。
 * 纯逻辑无 IO，供 TaskTranslationService 与单测共用。
 */
public final class TranslationSyncSupport {

    private TranslationSyncSupport() {
    }

    public static List<String> splitBlocks(String md) {
        List<String> blocks = new ArrayList<>();
        if (md == null || md.isBlank()) {
            return blocks;
        }
        StringBuilder cur = new StringBuilder();
        boolean inFence = false;
        for (String raw : md.replace("\r\n", "\n").split("\n", -1)) {
            String line = raw.stripTrailing();
            String trimmed = line.trim();
            boolean fence = trimmed.startsWith("```") || trimmed.startsWith("~~~");
            if (fence) {
                inFence = !inFence;
                appendLine(cur, line);
                continue;
            }
            if (!inFence && trimmed.isEmpty()) {
                flush(blocks, cur);
                continue;
            }
            if (!inFence && isHeading(trimmed)) {
                flush(blocks, cur);
                blocks.add(trimmed);
                continue;
            }
            appendLine(cur, line);
        }
        flush(blocks, cur);
        return blocks;
    }

    public static List<String> blockHashes(List<String> blocks) {
        List<String> out = new ArrayList<>(blocks.size());
        for (String b : blocks) {
            out.add(ContentRevision.of(b));
        }
        return out;
    }

    public static String joinBlocks(List<String> blocks) {
        return String.join("\n\n", blocks).strip();
    }

    /** 当前块指纹与上次同步基线是否不同（无基线视为全部变化） */
    public static boolean changed(List<String> currentHashes, List<String> baseline) {
        return baseline == null || !currentHashes.equals(baseline);
    }

    private static boolean isHeading(String trimmed) {
        return trimmed.matches("^#{1,6}\\s+.*");
    }

    private static void appendLine(StringBuilder cur, String line) {
        if (cur.length() > 0) {
            cur.append('\n');
        }
        cur.append(line);
    }

    private static void flush(List<String> blocks, StringBuilder cur) {
        String block = cur.toString().strip();
        if (!block.isEmpty()) {
            blocks.add(block);
        }
        cur.setLength(0);
    }
}