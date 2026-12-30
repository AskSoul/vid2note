package com.vid2note.pipeline;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 总结 Markdown → 导图树 JSON（技术文档 §5.5）：
 * 按 H1–H6 标题层级建树（## 一级分支、### 二级、#### 三级，确有更深标题继续向下挂；标题缺失上级时挂到最近上级），
 * 列表按缩进成层级、标题/列表后的正文段落与引用行挂到当前最深标题、**bold** 转 <b>。
 * 纯 Java 实现，浏览器端无需 markdown→tree 转换库。
 */
public final class MindmapParser {

    private MindmapParser() {
    }

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern LIST_ITEM = Pattern.compile("^(\\s*)(?:[-*+]|\\d+[.、)])\\s+(.*)$");

    /** 总结定位写入的要点末尾时间标记：导图节点文案里去掉，避免污染枝干文字。
     *
     *  ★2026-12-06 修复「导图里带时间戳」：总结提示词让模型写的是**中文全角**括号
     *  `【0:00】`（实测 summary.md 全是这种），而这里原来只匹配 ASCII 的 `[0:00]` →
     *  时间戳一个都没被剥掉，导图节点全部带着 【mm:ss】。
     *  现在两种括号都支持：`[...]` 与 `【...】`（含起止区间 `【1:20-2:30】`）。 */
    private static final Pattern TIME_TAG = Pattern.compile(
            "\\s*(?:\\[|【)\\s*\\d{1,2}:[0-5]\\d(?::[0-5]\\d)?\\s*(?:[-~–—]\\s*\\d{1,2}:[0-5]\\d(?::[0-5]\\d)?)?\\s*(?:\\]|】)");

    /** 抓取首个时间标记并换算秒数（单点/区间取起点；中文【】与 ASCII [] 都认） */
    private static final Pattern TS_VALUE = Pattern.compile(
            "(?:\\[|【)\\s*(\\d{1,2}):([0-5]\\d)(?::([0-5]\\d))?\\s*(?:[-~–—]\\s*\\d{1,2}:[0-5]\\d(?::[0-5]\\d)?)?\\s*(?:\\]|】)");

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public static class Node {
        private String content;
        private List<Node> children = new ArrayList<>();
        /** 节点对应视频时间（秒，可选；来自总结要点末尾时间标记，供导图点击跳转） */
        private Integer t;
        /** 根节点元数据：生成来源 llm / parser（旧文件缺失） */
        private String source;
        /** 根节点元数据：生成该导图时 summary.md 原文 SHA-256（旧导图指纹，兼容读取） */
        private String sourceSummaryRevision;
        /** 根节点元数据：生成该导图时 cues.json 原文 SHA-256（2026-12-28 #107 新导图指纹） */
        private String sourceCuesRev;

        public Node(String content) {
            this.content = content;
        }

        public String getContent() { return content; }
        public void setContent(String content) { this.content = content; }
        public List<Node> getChildren() { return children; }
        public void setChildren(List<Node> children) { this.children = children; }
        public Integer getT() { return t; }
        public void setT(Integer t) { this.t = t; }
        public String getSource() { return source; }
        public void setSource(String source) { this.source = source; }
        public String getSourceSummaryRevision() { return sourceSummaryRevision; }
        public void setSourceSummaryRevision(String sourceSummaryRevision) { this.sourceSummaryRevision = sourceSummaryRevision; }
        public String getSourceCuesRev() { return sourceCuesRev; }
        public void setSourceCuesRev(String sourceCuesRev) { this.sourceCuesRev = sourceCuesRev; }
    }

    private record Heading(int level, Node node) {
    }

    /** 解析过程中的标题/列表/段落状态（标题栈支持任意 H1–H6 层级） */
    private static final class ParseState {
        final Node root;
        final Deque<Heading> headings = new ArrayDeque<>();
        final Deque<Node> listStack = new ArrayDeque<>();
        final Deque<Integer> indentStack = new ArrayDeque<>();
        final List<String> paraTexts = new ArrayList<>();
        int paraLeading;
        boolean rootAssigned;

        ParseState(Node root) {
            this.root = root;
        }
    }

    public static Node parse(String markdown, String rootTitle) {
        Node root = new Node(inline(rootTitle == null || rootTitle.isBlank() ? "视频笔记" : rootTitle));
        ParseState st = new ParseState(root);
        boolean inFence = false;
        for (String raw : markdown.split("\n", -1)) {
            String line = raw.stripTrailing();
            String t = line.trim();
            if (t.startsWith("```")) {
                inFence = !inFence;
                continue;
            }
            if (inFence || t.isEmpty()) {
                continue;
            }
            Matcher heading = HEADING.matcher(t);
            if (heading.matches()) {
                handleHeading(st, heading.group(1).length(), heading.group(2));
                continue;
            }
            if (LIST_ITEM.matcher(line).matches()) {
                handleListItem(st, line);
                continue;
            }
            if (t.startsWith(">")) {
                handleQuote(st, t);
                continue;
            }
            handleParagraphLine(st, line, t);
        }
        flushPara(st);
        if (root.getChildren().isEmpty()) {
            root.getChildren().add(textNode(fallbackText(markdown)));
        }
        return root;
    }

    /** 标题入栈：首 H1 覆盖根标题；后续标题挂到最近更浅层标题（缺失中间层也不丢层级），后代深度不限 */
    private static void handleHeading(ParseState st, int level, String text) {
        if (level == 1 && !st.rootAssigned) {
            st.root.setContent(inline(text));
            st.rootAssigned = true;
            return;
        }
        flushPara(st);
        int effectiveLevel = level == 1 ? 2 : level; // 后续 H1 按顶层分支处理（兼容旧行为）
        while (!st.headings.isEmpty() && st.headings.peek().level() >= effectiveLevel) {
            st.headings.pop();
        }
        Node parent = currentHeading(st);
        Node node = textNode(text);
        parent.getChildren().add(node);
        st.headings.push(new Heading(effectiveLevel, node));
        clearLists(st);
    }

    private static Node currentHeading(ParseState st) {
        return st.headings.isEmpty() ? st.root : st.headings.peek().node();
    }

    private static void handleListItem(ParseState st, String line) {
        flushPara(st);
        Matcher m = LIST_ITEM.matcher(line);
        if (!m.matches()) {
            return;
        }
        int indent = m.group(1).length();
        while (!st.indentStack.isEmpty() && st.indentStack.peek() >= indent) {
            st.indentStack.pop();
            st.listStack.pop();
        }
        Node parent = st.listStack.isEmpty() ? currentHeading(st) : st.listStack.peek();
        Node node = textNode(m.group(2));
        parent.getChildren().add(node);
        st.indentStack.push(indent);
        st.listStack.push(node);
    }

    private static void handleQuote(ParseState st, String t) {
        flushPara(st);
        Node parent = st.listStack.isEmpty() ? currentHeading(st) : st.listStack.peek();
        parent.getChildren().add(textNode(t.substring(1)));
    }

    private static void handleParagraphLine(ParseState st, String line, String t) {
        if (st.paraTexts.isEmpty()) {
            st.paraLeading = line.length() - line.stripLeading().length();
        }
        st.paraTexts.add(t);
    }

    /** 段落缓冲落盘：连续段落合并为一个节点，挂到当前最深标题（缩进≥2 时挂到最后一个列表项） */
    private static void flushPara(ParseState st) {
        if (st.paraTexts.isEmpty()) {
            return;
        }
        String text = String.join(" ", st.paraTexts);
        st.paraTexts.clear();
        Node parent = st.paraLeading >= 2 && !st.listStack.isEmpty()
                ? st.listStack.peek()
                : currentHeading(st);
        parent.getChildren().add(textNode(text));
    }

    /** 构造节点：内容行内格式化（剥时间标记/转义 HTML/**bold** 转 <b>），同时记录首个时间戳秒数 */
    private static Node textNode(String raw) {
        Node n = new Node(inline(raw));
        Integer sec = firstTsSeconds(raw);
        if (sec != null) {
            n.setT(sec);
        }
        return n;
    }

    /** 提取文本中首个时间标记的起始秒数（[mm:ss] / 【h:mm:ss】 / 区间【1:20-2:30】；无则 null） */
    static Integer firstTsSeconds(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        Matcher m = TS_VALUE.matcher(s);
        if (!m.find()) {
            return null;
        }
        try {
            int a = Integer.parseInt(m.group(1));
            int b = Integer.parseInt(m.group(2));
            String c = m.group(3);
            return c != null ? a * 3600 + b * 60 + Integer.parseInt(c) : a * 60 + b;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void clearLists(ParseState st) {
        st.listStack.clear();
        st.indentStack.clear();
    }

    private static String fallbackText(String markdown) {
        String body = markdown.replaceAll("```[\\s\\S]*?```", " ").replaceAll("[#>*`\\-]|\\s+", " ").trim();
        return inline(body.length() > 200 ? body.substring(0, 200) + "…" : body);
    }

    /** 行内格式：转义 HTML → 去时间标记 → **bold** 转 <b> → 去除反引号/链接/删除线 */
    static String inline(String s) {
        String x = s.trim();
        x = x.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        x = TIME_TAG.matcher(x).replaceAll("");
        x = x.replaceAll("\\*\\*(.+?)\\*\\*", "<b>$1</b>");
        x = x.replace("`", "");
        x = x.replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1");
        x = x.replaceAll("~~(.+?)~~", "$1");
        return x;
    }
}
