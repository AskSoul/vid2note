package com.vid2note.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 2026-12-28 LLM 导图大纲解析：JSON 提取/清洗/时间戳/防爆阈值/失败返回 null。 */
class MindmapOutlineParserTest {

    @Test
    void parsesPlainJsonWithTimestamps() {
        String raw = """
                {"content":"模型主题","children":[
                  {"content":"主分支一","children":[
                    {"content":"子节点 A","t":754},
                    {"content":"子节点 B","t":"812"}
                  ]},
                  {"content":"主分支二（区间）","t":83}
                ]}
                """;
        MindmapParser.Node tree = MindmapOutlineParser.parse(raw, "视频标题", "rev1");
        assertNotNull(tree);
        assertEquals("视频标题", tree.getContent());
        assertEquals("llm", tree.getSource());
        assertEquals("rev1", tree.getSourceCuesRev());
        assertEquals(2, tree.getChildren().size());
        MindmapParser.Node b1 = tree.getChildren().get(0);
        assertEquals("主分支一", b1.getContent());
        assertEquals(2, b1.getChildren().size());
        assertEquals(754, b1.getChildren().get(0).getT());
        assertEquals(812, b1.getChildren().get(1).getT());
        assertEquals(83, tree.getChildren().get(1).getT());
    }

    @Test
    void acceptsFencedJsonAndSurroundingText() {
        String raw = "好的，这是导图：\n```json\n{\"content\":\"t\",\"children\":[{\"content\":\"分支\"}]}\n```\n请查收。";
        MindmapParser.Node tree = MindmapOutlineParser.parse(raw, "标题", "r");
        assertNotNull(tree);
        assertEquals("分支", tree.getChildren().get(0).getContent());
    }

    @Test
    void keepsBroadStructureWithoutContentQuotas() {
        // 无固定分支/层级配额：5 个分支 + 深层链路均保留（不超过极端防爆阈值即可）
        StringBuilder deep = new StringBuilder("{\"content\":\"叶子\"}");
        for (int i = 0; i < 6; i++) {
            deep = new StringBuilder("{\"content\":\"层" + i + "\",\"children\":[" + deep + "]}");
        }
        String raw = "{\"content\":\"根\",\"children\":[{\"content\":\"b1\"},{\"content\":\"b2\"},{\"content\":\"b3\"},{\"content\":\"b4\"},{\"content\":\"b5\"}," + deep + "]}";
        MindmapParser.Node tree = MindmapOutlineParser.parse(raw, "标题", "r");
        assertNotNull(tree);
        assertEquals(6, tree.getChildren().size());
        // 深层链路保留（层5→层4→…→层0→叶子 = 7 节点，自 deep 子树起计）
        MindmapParser.Node cur = tree.getChildren().get(5);
        int depth = 1;
        while (!cur.getChildren().isEmpty()) {
            cur = cur.getChildren().get(0);
            depth++;
        }
        assertEquals(7, depth);
    }

    @Test
    void escapesHtmlAndStripsTimestampFromContent() {
        String raw = "{\"content\":\"根\",\"children\":[{\"content\":\"<script>alert(1)</script> 观点【12:34】\"},{\"content\":\"**加粗** 要点[1:02:03]\"}]}";
        MindmapParser.Node tree = MindmapOutlineParser.parse(raw, "标题", "r");
        assertNotNull(tree);
        String c0 = tree.getChildren().get(0).getContent();
        assertFalse(c0.contains("<script>"));
        assertTrue(c0.contains("&lt;script&gt;"));
        assertFalse(c0.contains("12:34"));
        assertEquals(754, tree.getChildren().get(0).getT()); // 文案内时间标记兜底成 t
        assertTrue(tree.getChildren().get(1).getContent().contains("<b>加粗</b>"));
        assertEquals(3723, tree.getChildren().get(1).getT());
    }

    @Test
    void dropsInvalidTimestamps() {
        String raw = "{\"content\":\"根\",\"children\":[{\"content\":\"a\",\"t\":-1},{\"content\":\"b\",\"t\":\"abc\"},{\"content\":\"c\",\"t\":99999999}]}";
        MindmapParser.Node tree = MindmapOutlineParser.parse(raw, "标题", "r");
        assertNotNull(tree);
        assertEquals(3, tree.getChildren().size());
        assertNull(tree.getChildren().get(0).getT());
        assertNull(tree.getChildren().get(1).getT());
        assertNull(tree.getChildren().get(2).getT());
    }

    @Test
    void invalidOrEmptyOutputReturnsNull() {
        assertNull(MindmapOutlineParser.parse(null, "t", "r"));
        assertNull(MindmapOutlineParser.parse("", "t", "r"));
        assertNull(MindmapOutlineParser.parse("not json", "t", "r"));
        assertNull(MindmapOutlineParser.parse("{\"content\":\"根\",\"children\":[]}", "t", "r"));
        assertNull(MindmapOutlineParser.parse("{\"content\":\"根\",\"children\":[{\"content\":\"  \"}]}", "t", "r"));
    }

    @Test
    void truncatesExtremeContentAndNodeCount() {
        String longText = "字".repeat(260);
        String raw = "{\"content\":\"根\",\"children\":[{\"content\":\"" + longText + "\"}]}";
        MindmapParser.Node tree = MindmapOutlineParser.parse(raw, "标题", "r");
        assertNotNull(tree);
        assertTrue(tree.getChildren().get(0).getContent().length() <= 201);

        StringBuilder items = new StringBuilder();
        for (int i = 0; i < 900; i++) {
            if (i > 0) items.append(',');
            items.append("{\"content\":\"节点").append(i).append("\"}");
        }
        MindmapParser.Node capped = MindmapOutlineParser.parse("{\"content\":\"根\",\"children\":[" + items + "]}", "标题", "r");
        assertNotNull(capped);
        assertEquals(799, capped.getChildren().size()); // 含根 800 上限
    }

    @Test
    void rootFallsBackToModelThemeWhenTitleBlank() {
        String raw = "{\"content\":\"主题\",\"children\":[{\"content\":\"分支\"}]}";
        MindmapParser.Node tree = MindmapOutlineParser.parse(raw, "  ", "r");
        assertNotNull(tree);
        assertEquals("主题", tree.getContent());
    }

    @Test
    void discardsTimestampBeyondVideoDuration() {
        String raw = "{\"content\":\"根\",\"children\":[{\"content\":\"a\",\"t\":10},{\"content\":\"b\",\"t\":999}]}";
        MindmapParser.Node tree = MindmapOutlineParser.parse(raw, "标题", "r", 120.0);
        assertNotNull(tree);
        assertEquals(10, tree.getChildren().get(0).getT());
        assertNull(tree.getChildren().get(1).getT());
    }

    @Test
    void promptHasNoFixedQuotas() {
        assertTrue(MindmapPrompts.OUTLINE_SYSTEM.contains("不设固定分支数、节点数、层级数或字数配额"));
        assertTrue(MindmapPrompts.OUTLINE_SYSTEM.contains("\"children\""));
        assertTrue(MindmapPrompts.OUTLINE_SYSTEM.contains("禁止跨行借用"));
        assertTrue(MindmapPrompts.transcriptUser("标题", "[0:01] 内容").contains("带时间戳文稿"));
        assertTrue(MindmapPrompts.transcriptUser("标题", "[0:01] 内容").contains("[0:01] 内容"));
        assertTrue(MindmapPrompts.summaryUser("标题", "总结").contains("视频总结"));
        assertTrue(MindmapPrompts.fusedMapRule().contains(MindmapPrompts.FUSED_MAP_DELIMITER));
    }
}
