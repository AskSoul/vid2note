package com.vid2note.pipeline;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 总结 Markdown → 思维导图树 JSON（技术文档 §5.5）：
 * ## 为一级分支、### 为二级、列表按缩进成层级、引用行转普通节点、**bold** 转 <b>。
 * 纯 Java 实现，浏览器端无需 markdown→tree 转换库。
 */
public final class MindmapParser {

    private MindmapParser() {
    }

    private static final Pattern LIST_ITEM = Pattern.compile("^(\\s*)(?:[-*+]|\\d+[.、)])\\s+(.*)$");

    /** 总结定位写入的要点末尾时间标记：导图节点文案里去掉，避免污染枝干文字。
     *
     *  ★2026-12-06 修复「思维导图里带时间戳」：总结提示词让模型写的是**中文全角**括号
     *  `【0:00】`（实测 summary.md 全是这种），而这里原来只匹配 ASCII 的 `[0:00]` →
     *  时间戳一个都没被剥掉，导图节点全部带着 【mm:ss】。
     *  现在两种括号都支持：`[...]` 与 `【...】`（含起止区间 `【1:20-2:30】`）。 */
    private static final Pattern TIME_TAG = Pattern.compile(
            "\\s*(?:\\[|【)\\s*\\d{1,2}:[0-5]\\d(?::[0-5]\\d)?\\s*(?:[-~–—]\\s*\\d{1,2}:[0-5]\\d(?::[0-5]\\d)?)?\\s*(?:\\]|】)");

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public static class Node {
        private String content;
        private List<Node> children = new ArrayList<>();

        public Node(String content) {
            this.content = content;
        }

        public String getContent() { return content; }
        public void setContent(String content) { this.content = content; }
        public List<Node> getChildren() { return children; }
        public void setChildren(List<Node> children) { this.children = children; }
    }

    public static Node parse(String markdown, String rootTitle) {
        Node root = new Node(inline(rootTitle == null || rootTitle.isBlank() ? "视频笔记" : rootTitle));
        Node curH2 = null;
        Node curH3 = null;
        java.util.Deque<Node> nodeStack = new java.util.ArrayDeque<>();
        java.util.Deque<Integer> indentStack = new java.util.ArrayDeque<>();
        boolean inFence = false;
        boolean rootAssigned = false;

        // 段落缓冲：连续的非结构行（普通段落，如「一句话主题」的正文）合并为所属分支的一个节点
        List<String> paraTexts = new ArrayList<>();
        int paraLeading = 0;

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

            if (t.startsWith("#### ")) {
                flushPara(paraTexts, paraLeading, nodeStack, curH2, curH3, root);
                Node n = new Node(inline(t.substring(5)));
                (curH3 != null ? curH3 : curH2 != null ? curH2 : root).getChildren().add(n);
                clearLists(nodeStack, indentStack);
                continue;
            }
            if (t.startsWith("### ")) {
                flushPara(paraTexts, paraLeading, nodeStack, curH2, curH3, root);
                Node n = new Node(inline(t.substring(4)));
                (curH2 != null ? curH2 : root).getChildren().add(n);
                curH3 = n;
                clearLists(nodeStack, indentStack);
                continue;
            }
            if (t.startsWith("## ")) {
                flushPara(paraTexts, paraLeading, nodeStack, curH2, curH3, root);
                Node n = new Node(inline(t.substring(3)));
                root.getChildren().add(n);
                curH2 = n;
                curH3 = null;
                clearLists(nodeStack, indentStack);
                continue;
            }
            if (t.startsWith("# ")) {
                if (!rootAssigned) {
                    root.setContent(inline(t.substring(2)));
                    rootAssigned = true;
                } else {
                    flushPara(paraTexts, paraLeading, nodeStack, curH2, curH3, root);
                    Node n = new Node(inline(t.substring(2)));
                    root.getChildren().add(n);
                    curH2 = n;
                    curH3 = null;
                    clearLists(nodeStack, indentStack);
                }
                continue;
            }

            Matcher m = LIST_ITEM.matcher(line);
            if (m.matches()) {
                flushPara(paraTexts, paraLeading, nodeStack, curH2, curH3, root);
                int indent = m.group(1).length();
                while (!indentStack.isEmpty() && indentStack.peek() >= indent) {
                    indentStack.pop();
                    nodeStack.pop();
                }
                Node parent = nodeStack.isEmpty()
                        ? (curH3 != null ? curH3 : curH2 != null ? curH2 : root)
                        : nodeStack.peek();
                Node n = new Node(inline(m.group(2)));
                parent.getChildren().add(n);
                indentStack.push(indent);
                nodeStack.push(n);
                continue;
            }

            if (t.startsWith(">")) {
                flushPara(paraTexts, paraLeading, nodeStack, curH2, curH3, root);
                Node parent = nodeStack.isEmpty()
                        ? (curH3 != null ? curH3 : curH2 != null ? curH2 : root)
                        : nodeStack.peek();
                parent.getChildren().add(new Node(inline(t.substring(1))));
                continue;
            }

            // 普通段落行：进入缓冲（缩进≥2 且处于列表内时视为列表项的补充说明）
            if (paraTexts.isEmpty()) {
                paraLeading = line.length() - line.stripLeading().length();
            }
            paraTexts.add(t);
        }
        flushPara(paraTexts, paraLeading, nodeStack, curH2, curH3, root);

        if (root.getChildren().isEmpty()) {
            // 解析结果为空（模型未遵循结构）：退化为整段文本节点
            String body = markdown.replaceAll("```[\\s\\S]*?```", " ").replaceAll("[#>*`\\-]|\\s+", " ").trim();
            root.getChildren().add(new Node(inline(body.length() > 200 ? body.substring(0, 200) + "…" : body)));
        }
        return root;
    }

    /** 段落缓冲落盘：连续段落合并为一个节点，挂到当前分支（缩进≥2 时挂到最后一个列表项） */
    private static void flushPara(List<String> buf, int leading,
                                  java.util.Deque<Node> nodeStack, Node curH2, Node curH3, Node root) {
        if (buf.isEmpty()) {
            return;
        }
        String text = String.join(" ", buf);
        buf.clear();
        Node parent = leading >= 2 && !nodeStack.isEmpty()
                ? nodeStack.peek()
                : (curH3 != null ? curH3 : curH2 != null ? curH2 : root);
        parent.getChildren().add(new Node(inline(text)));
    }

    private static void clearLists(java.util.Deque<Node> nodeStack, java.util.Deque<Integer> indentStack) {
        nodeStack.clear();
        indentStack.clear();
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
