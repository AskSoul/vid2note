package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MindmapParserTest {

    private final ObjectMapper om = new ObjectMapper();

    @Test
    void parsesHeadingsListsAndBold() throws Exception {
        String md = """
                # 视频标题

                ## 一句话主题
                - 讲述如何**高效学习**

                ## 核心观点
                - 观点一
                - 观点二
                  - 细节 2.1
                  - 细节 2.2

                ## 原文关键句
                > 学习是复利
                """;
        MindmapParser.Node root = MindmapParser.parse(md, "默认标题");

        // 文稿中首个 H1「视频标题」覆盖默认根标题
        assertEquals("视频标题", root.getContent());
        assertEquals(3, root.getChildren().size());

        // 一句话主题下的列表项，bold 转 <b>
        MindmapParser.Node theme = root.getChildren().get(0);
        assertTrue(theme.getChildren().get(0).getContent().contains("<b>高效学习</b>"));

        // 核心观点下的嵌套列表
        MindmapParser.Node h2 = root.getChildren().get(1);
        assertEquals("核心观点", h2.getContent());
        assertEquals(2, h2.getChildren().size());
        MindmapParser.Node item2 = h2.getChildren().get(1);
        assertEquals(2, item2.getChildren().size());
        assertEquals("细节 2.1", item2.getChildren().get(0).getContent());

        // 引用行转为普通节点
        assertEquals("学习是复利", root.getChildren().get(2).getChildren().get(0).getContent());

        String json = om.writeValueAsString(root);
        assertTrue(json.contains("\"content\""));
        assertTrue(json.contains("\"children\""));
    }

    @Test
    void firstH1BecomesRoot() {
        String md = "# 我的主题\n\n## 分支\n- 要点";
        MindmapParser.Node root = MindmapParser.parse(md, "fallback");
        assertEquals("我的主题", root.getContent());
        assertEquals(1, root.getChildren().size());
    }

    @Test
    void proseUnderHeadingBecomesNode() {
        // 「一句话主题」的正文是普通段落（非列表项），必须进入导图
        String md = """
                ## 一句话主题
                系统讲解SpringCloud微服务开发实战。

                ## 核心观点
                - 观点A
                """;
        MindmapParser.Node root = MindmapParser.parse(md, "t");
        MindmapParser.Node theme = root.getChildren().get(0);
        assertEquals("一句话主题", theme.getContent());
        assertEquals(1, theme.getChildren().size());
        assertTrue(theme.getChildren().get(0).getContent().contains("SpringCloud"));
    }

    @Test
    void consecutiveProseLinesMergeIntoOneNode() {
        String md = """
                ## 一句话主题
                这是一段
                被换行拆开的主题描述。
                """;
        MindmapParser.Node root = MindmapParser.parse(md, "t");
        MindmapParser.Node theme = root.getChildren().get(0);
        assertEquals(1, theme.getChildren().size());
        assertEquals("这是一段 被换行拆开的主题描述。", theme.getChildren().get(0).getContent());
    }

    @Test
    void proseAfterListAttachesBackToHeading() {
        String md = """
                ## 方法与步骤
                - 第一步
                - 第二步

                以上步骤按顺序执行即可。
                """;
        MindmapParser.Node root = MindmapParser.parse(md, "t");
        MindmapParser.Node h = root.getChildren().get(0);
        // 段落缩进为 0 → 挂回标题而不是最后一个列表项
        assertEquals(3, h.getChildren().size());
        assertTrue(h.getChildren().get(2).getContent().contains("按顺序执行"));
    }

    @Test
    void unorderedTextFallsBackToSingleChild() {
        String md = "就是一段没有结构的话";
        MindmapParser.Node root = MindmapParser.parse(md, "t");
        assertEquals(1, root.getChildren().size());
        assertTrue(root.getChildren().get(0).getContent().contains("没有结构"));
    }

    @Test
    void htmlIsEscaped() {
        String out = MindmapParser.inline("<script>alert(1)</script>");
        assertTrue(out.contains("&lt;script&gt;"));
    }

    @Test
    void stripsTimeTagsFromNodes() {
        String md = """
                ## 核心观点
                - 观点一 [12:34]
                - 观点二 [1:02:03]
                - 观点三 [0:39-0:46]
                - 观点四 [0:48~1:05]
                - 不是标记的 12:34 保留
                """;
        MindmapParser.Node root = MindmapParser.parse(md, "t");
        MindmapParser.Node h = root.getChildren().get(0);
        assertEquals("观点一", h.getChildren().get(0).getContent());
        assertEquals("观点二", h.getChildren().get(1).getContent());
        assertEquals("观点三", h.getChildren().get(2).getContent());
        assertEquals("观点四", h.getChildren().get(3).getContent());
        assertEquals("不是标记的 12:34 保留", h.getChildren().get(4).getContent());
    }

    @Test
    void timeLabelFormatsByVideoLength() {
        // <1 小时：mm:ss；≥1 小时：h:mm:ss
        assertEquals("2:05", SummarizeStep.timeLabel(125.7, false));
        assertEquals("1:02:03", SummarizeStep.timeLabel(3723.0, true));
        assertEquals("0:00", SummarizeStep.timeLabel(0, false));
    }
}
