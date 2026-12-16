package com.vid2note.memory;

import java.util.ArrayList;
import java.util.List;

/**
 * 流式哨兵剥离器（#65 P0，2026-12-04）。
 * <p>
 * 模型在正文中输出 {@code [[MEMO scope=... title=...]]内容[[/MEMO]]}，本过滤器把该段从**发给前端的流**里剥离，
 * 收集成 {@link AiMemoryService.MemoItem} 待落库；普通正文原样透传。
 * <p>
 * 关键点：哨兵可能被切分到多个 delta 里（如 "[[ME" + "MO ..."），所以尾部可能是哨兵前缀时必须缓冲，
 * 不能立即发送；流结束（{@link #finish()}）时仍未闭合则原样吐回，绝不吞用户可见内容。
 */
public class MemoStreamFilter {

    private static final String OPEN = "[[MEMO";
    private static final String CLOSE = "[[/MEMO]]";

    private final StringBuilder buf = new StringBuilder();
    private final List<AiMemoryService.MemoItem> items = new ArrayList<>();
    private boolean inside = false;
    private boolean closed = false;

    /** 送入一段 delta 文本，返回可立即发给前端的安全文本（可能为空串） */
    public String feed(String chunk) {
        if (chunk == null || chunk.isEmpty()) {
            return "";
        }
        buf.append(chunk);
        StringBuilder out = new StringBuilder();
        while (buf.length() > 0) {
            if (!inside) {
                int i = indexOfIgnoreCase(buf, OPEN);
                if (i >= 0) {
                    // 哨兵开始：前面内容可安全输出
                    out.append(buf, 0, i);
                    buf.delete(0, i + OPEN.length());
                    inside = true;
                    continue;
                }
                // 未找到哨兵：但尾部可能是前缀（跨 delta 切分）→ 保留
                int keep = partialPrefixLen(buf);
                if (keep > 0) {
                    out.append(buf, 0, buf.length() - keep);
                    buf.delete(0, buf.length() - keep);
                } else {
                    out.append(buf);
                    buf.setLength(0);
                }
                break;
            } else {
                int j = indexOfIgnoreCase(buf, CLOSE);
                if (j >= 0) {
                    String head = buf.substring(0, j);
                    buf.delete(0, j + CLOSE.length());
                    parseItem(head);
                    inside = false;
                    continue;
                }
                break; // 等待哨兵结束
            }
        }
        return out.toString();
    }

    /** 流结束：吐回未闭合的残料（避免吞内容）；返回剩余安全文本 */
    public String finish() {
        if (closed) {
            return "";
        }
        closed = true;
        if (buf.length() == 0) {
            return "";
        }
        String rest = buf.toString();
        buf.setLength(0);
        if (inside) {
            // 未闭合：原样吐出（含 [[MEMO 开头），保证用户能看到模型实际说了什么
            inside = false;
            return OPEN + rest;
        }
        return rest;
    }

    /** 已解析出的记忆条目（finish 后取） */
    public List<AiMemoryService.MemoItem> items() {
        return new ArrayList<>(items);
    }

    private void parseItem(String head) {
        String attrs = "";
        String body = head;
        // OPEN 之后紧跟属性串，直到第一个 ']]'
        int end = head.indexOf("]]");
        if (end >= 0) {
            attrs = head.substring(0, end).trim();
            body = head.substring(end + 2);
        }
        String scope = "global";
        String title = null;
        for (String token : attrs.split("\\s+")) {
            int eq = token.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = token.substring(0, eq).toLowerCase();
            String v = token.substring(eq + 1).replaceAll("^[\"']|[\"']$", "").trim();
            if ("scope".equals(k)) {
                scope = v;
            } else if ("title".equals(k)) {
                title = v;
            }
        }
        String content = body == null ? "" : body.trim();
        if (!content.isEmpty()) {
            items.add(new AiMemoryService.MemoItem(scope, title, content));
        }
    }

    private static int indexOfIgnoreCase(StringBuilder sb, String needle) {
        return sb.toString().toLowerCase().indexOf(needle.toLowerCase());
    }

    /** buf 尾部与 OPEN 的最长前缀匹配长度（0=无） */
    private static int partialPrefixLen(StringBuilder sb) {
        int max = Math.min(sb.length(), OPEN.length() - 1);
        String lower = sb.toString().toLowerCase();
        for (int len = max; len > 0; len--) {
            if (lower.endsWith(OPEN.toLowerCase().substring(0, len))) {
                return len;
            }
        }
        return 0;
    }
}