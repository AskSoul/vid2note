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
    void preservesHeadingHierarchyH2ToH4WithChildren() {
        String md = """
                ## 主题一
                ### 小节A
                #### 细目1
                - 要点1
                细目说明段落
                #### 细目2
                - 要点2
                ### 小节B
                - 要点B
                ## 主题二
                """;
        MindmapParser.Node root = MindmapParser.parse(md, "t");
        assertEquals(2, root.getChildren().size());
        MindmapParser.Node theme1 = root.getChildren().get(0);
        MindmapParser.Node theme2 = root.getChildren().get(1);
        assertEquals("主题一", theme1.getContent());
        assertEquals("主题二", theme2.getContent());
        assertEquals(2, theme1.getChildren().size());

        MindmapParser.Node secA = theme1.getChildren().get(0);
        assertEquals("小节A", secA.getContent());
        assertEquals(2, secA.getChildren().size());
        MindmapParser.Node detail1 = secA.getChildren().get(0);
        assertEquals("细目1", detail1.getContent());
        assertEquals(2, detail1.getChildren().size());
        assertEquals("要点1", detail1.getChildren().get(0).getContent());
        assertEquals("细目说明段落", detail1.getChildren().get(1).getContent());
        MindmapParser.Node detail2 = secA.getChildren().get(1);
        assertEquals("细目2", detail2.getContent());
        assertEquals(1, detail2.getChildren().size());
        assertEquals("要点2", detail2.getChildren().get(0).getContent());

        MindmapParser.Node secB = theme1.getChildren().get(1);
        assertEquals("小节B", secB.getContent());
        assertEquals(1, secB.getChildren().size());
        assertEquals("要点B", secB.getChildren().get(0).getContent());
    }

    @Test
    void supportsDeeperHeadingLevelsFiveAndSix() {
        String md = """
                ## 一级主题
                ### 二级主题
                #### 三级主题
                ##### 四级主题
                ###### 五级主题
                - 最深层要点
                """;
        MindmapParser.Node root = MindmapParser.parse(md, "t");
        MindmapParser.Node n = root.getChildren().get(0);
        assertEquals("一级主题", n.getContent());
        n = n.getChildren().get(0);
        assertEquals("二级主题", n.getContent());
        n = n.getChildren().get(0);
        assertEquals("三级主题", n.getContent());
        n = n.getChildren().get(0);
        assertEquals("四级主题", n.getContent());
        n = n.getChildren().get(0);
        assertEquals("五级主题", n.getContent());
        assertEquals(1, n.getChildren().size());
        assertEquals("最深层要点", n.getChildren().get(0).getContent());
    }

    @Test
    void skippedHeadingLevelAttachesToNearestExistingAncestor() {
        String md = """
                ## 主题
                #### 跳级细目
                ##### 更深细目
                ### 回到二级
                - 要点
                """;
        MindmapParser.Node root = MindmapParser.parse(md, "t");
        MindmapParser.Node theme = root.getChildren().get(0);
        assertEquals("主题", theme.getContent());
        assertEquals(2, theme.getChildren().size());
        MindmapParser.Node skipped = theme.getChildren().get(0);
        assertEquals("跳级细目", skipped.getContent());
        MindmapParser.Node deeper = skipped.getChildren().get(0);
        assertEquals("更深细目", deeper.getContent());
        MindmapParser.Node back = theme.getChildren().get(1);
        assertEquals("回到二级", back.getContent());
        assertEquals(1, back.getChildren().size());
        assertEquals("要点", back.getChildren().get(0).getContent());
    }

    @Test
    void timeLabelFormatsByVideoLength() {
        // <1 小时：mm:ss；≥1 小时：h:mm:ss
        assertEquals("2:05", SummarizeStep.timeLabel(125.7, false));
        assertEquals("1:02:03", SummarizeStep.timeLabel(3723.0, true));
        assertEquals("0:00", SummarizeStep.timeLabel(0, false));
    }

    @Test
    void capturesFirstTimestampSecondsAndStripsFromContent() {
        String md = """
                ## 主题
                - 第一点【12:34】补充 [13:20]
                - 长视频要点【1:02:03】
                - 区间要点【1:20-2:30】
                - 没有时间标记
                """;
        MindmapParser.Node root = MindmapParser.parse(md, "t");
        MindmapParser.Node theme = root.getChildren().get(0);
        MindmapParser.Node item1 = theme.getChildren().get(0);
        assertEquals(754, item1.getT());
        assertEquals("第一点补充", item1.getContent());
        assertEquals(3723, theme.getChildren().get(1).getT());
        assertEquals(80, theme.getChildren().get(2).getT());
        assertEquals("区间要点", theme.getChildren().get(2).getContent());
        assertEquals(null, theme.getChildren().get(3).getT());
        assertEquals(null, MindmapParser.firstTsSeconds("无标记文本"));
        assertEquals(754, MindmapParser.firstTsSeconds("前缀【12:34-13:20】后缀"));
    }
}
