package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * LLM 导图大纲 JSON → 导图树（2026-12-28 路线 B）：
 * 宽容提取 JSON（可带 ```json 围栏/前后杂文）→ 校验并清洗节点（HTML 转义/去时间戳/保留 t）；
 * 不设内容配额；仅保留极端防爆阈值（防模型异常输出拖垮渲染）：节点数上限 800、深度上限 16、单节点文字上限 200 字。
 * 无法解析或无有效分支时返回 null，由调用方写失败原因占位。
 */
public final class MindmapOutlineParser {

    private static final ObjectMapper OM = new ObjectMapper();
    /** 极端防爆阈值：不是内容约束，正常视频大纲远低于此 */
    private static final int MAX_NODES = 800;
    private static final int MAX_DEPTH = 16;
    private static final int MAX_CONTENT_CHARS = 200;
    private static final int MAX_T_SECONDS = 1_000_000;

    private MindmapOutlineParser() {
    }

    /**
     * 解析 LLM 原始回复为导图树；根节点统一使用视频标题（taskTitle 为空时回退模型给的根主题）。
     * @param sourceCuesRev 生成该导图时的 cues.json 原文指纹（2026-12-28 #107 稿指纹，写入根节点 sourceCuesRev）
     * @return 合法树（source=llm、sourceCuesRev=文稿指纹）或 null（不可用）
     */
    public static MindmapParser.Node parse(String raw, String taskTitle, String sourceCuesRev) {
        return parse(raw, taskTitle, sourceCuesRev, null);
    }

    /**
     * @param durationSeconds 视频时长（秒，可 null=未知）；t 超过视频时长视为非法丢弃
     */
    public static MindmapParser.Node parse(String raw, String taskTitle, String sourceCuesRev, Double durationSeconds) {
        JsonNode root = extractObject(raw);
        if (root == null) {
            return null;
        }
        int[] count = {1};
        List<MindmapParser.Node> children = buildChildren(root.get("children"), 1, count, durationSeconds);
        if (children.isEmpty()) {
            return null;
        }
        String title = taskTitle == null ? "" : taskTitle.trim();
        String rootContent = !title.isEmpty() ? MindmapParser.inline(title) : sanitize(root.path("content").asText(""));
        if (rootContent.isBlank()) {
            rootContent = "视频笔记";
        }
        MindmapParser.Node tree = new MindmapParser.Node(rootContent);
        tree.setChildren(children);
        tree.setSource("llm");
        tree.setSourceCuesRev(sourceCuesRev);
        return tree;
    }

    private static List<MindmapParser.Node> buildChildren(JsonNode arr, int depth, int[] count, Double durationSeconds) {
        List<MindmapParser.Node> out = new ArrayList<>();
        if (arr == null || !arr.isArray() || depth > MAX_DEPTH) {
            return out;
        }
        for (JsonNode item : arr) {
            if (count[0] >= MAX_NODES) {
                break;
            }
            if (item == null || !item.isObject()) {
                continue;
            }
            String rawContent = item.path("content").asText("");
            String content = sanitize(rawContent);
            if (content.isBlank()) {
                continue;
            }
            count[0]++;
            MindmapParser.Node node = new MindmapParser.Node(content);
            Integer t = readT(item, rawContent, durationSeconds);
            if (t != null) {
                node.setT(t);
            }
            List<MindmapParser.Node> kids = buildChildren(item.get("children"), depth + 1, count, durationSeconds);
            if (!kids.isEmpty()) {
                node.setChildren(kids);
            }
            out.add(node);
        }
        return out;
    }

    /** 节点文案清洗：去列表/标题前缀 → 截断过长的极端文本 → MindmapParser.inline（转义 HTML/去时间戳/bold 转 <b>） */
    static String sanitize(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim().replaceFirst("^\\s*(?:#{1,6}\\s+|[-*+]\\s+)", "").trim();
        if (s.length() > MAX_CONTENT_CHARS) {
            s = s.substring(0, MAX_CONTENT_CHARS - 1) + "…";
        }
        return MindmapParser.inline(s).trim();
    }

    /** 读取节点秒数：优先 JSON t（非负整数/纯数字串），缺失时从节点文案里的时间标记兜底提取；超过视频时长则丢弃 */
    private static Integer readT(JsonNode item, String rawContent, Double durationSeconds) {
        Integer t = readExplicitT(item);
        if (t == null && (!item.has("t") || item.get("t").isNull())) {
            t = MindmapParser.firstTsSeconds(rawContent);
        }
        if (t == null) {
            return null;
        }
        if (durationSeconds != null && durationSeconds >= 0 && t > (int) Math.ceil(durationSeconds)) {
            return null;
        }
        return t;
    }

    private static Integer readExplicitT(JsonNode item) {
        if (!item.has("t") || item.get("t").isNull()) {
            return null;
        }
        JsonNode t = item.get("t");
        long v = -1;
        if (t.isIntegralNumber()) {
            v = t.asLong();
        } else if (t.isTextual() && t.asText().trim().matches("\\d{1,7}")) {
            v = Long.parseLong(t.asText().trim());
        }
        if (v >= 0 && v <= MAX_T_SECONDS) {
            return (int) v;
        }
        return null;
    }

    private static JsonNode extractObject(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            JsonNode n = OM.readTree(raw.substring(start, end + 1));
            return n != null && n.isObject() ? n : null;
        } catch (Exception e) { /* JSON 片段解析失败返回 null */
            return null;
        }
    }
}
