package com.vid2note.pipeline;

import com.vid2note.asr.Cue;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 导图时间锚点确定性校验（#107/#110）：中文/英文匹配、纠偏、强弱匹配补齐、合法 t 保留、父节点回退最早子锚点。 */
class MindmapTimeGrounderTest {

    private static final List<Cue> CUES = List.of(
            new Cue(0, 4, "今天聊聊2026全球经济走势与投资机会"),
            new Cue(10, 14, "人工智能安全风险与监管框架"),
            new Cue(20, 24, "人工智能艺术创作工具介绍"),
            new Cue(30, 34, "Artificial intelligence safety risks and regulation"));

    private static MindmapParser.Node node(String content, Integer t) {
        MindmapParser.Node n = new MindmapParser.Node(content);
        if (t != null) {
            n.setT(t);
        }
        return n;
    }

    private static MindmapParser.Node tree(MindmapParser.Node... children) {
        MindmapParser.Node root = new MindmapParser.Node("视频标题");
        root.setChildren(new java.util.ArrayList<>(List.of(children)));
        return root;
    }

    @Test
    void chineseKeywordWithoutTIsFilledAtHighConfidence() {
        MindmapParser.Node root = tree(node("全球经济", null));
        MindmapTimeGrounder.ground(root, CUES);
        assertEquals(0, root.getChildren().get(0).getT());
    }

    @Test
    void wrongTimestampIsCorrectedByStrongerTranscriptMatch() {
        // 「安全风险」在 cue 10 强匹配；t=20 附近 cue 20 是艺术创作，无「安全」token → 纠正到 10
        MindmapParser.Node root = tree(node("安全风险", 20));
        MindmapTimeGrounder.ground(root, CUES);
        assertEquals(10, root.getChildren().get(0).getT());
    }

    @Test
    void reliableExistingTimestampNearMatchingCueIsKept() {
        MindmapParser.Node root = tree(node("人工智能安全", 10));
        MindmapTimeGrounder.ground(root, CUES);
        assertEquals(10, root.getChildren().get(0).getT());
    }

    @Test
    void unmatchedNodeWithoutTStaysNull() {
        MindmapParser.Node root = tree(node("完全无关内容", null), node("量子纠缠拓扑", null));
        MindmapTimeGrounder.ground(root, CUES);
        assertNull(root.getChildren().get(0).getT(), "全篇均无关键词命中时不编造 t");
        assertNull(root.getChildren().get(1).getT());
    }

    @Test
    void validExistingTimestampWithoutNearMatchIsRetained() {
        MindmapParser.Node root = tree(node("完全无关内容", 15), node("量子纠缠拓扑", 45));
        MindmapTimeGrounder.ground(root, CUES, 60.0);
        assertEquals(15, root.getChildren().get(0).getT(), "合法 t（时长范围内）不因附近未命中且无更强匹配被清空");
        assertEquals(45, root.getChildren().get(1).getT());
    }

    @Test
    void weakerMatchFallsBackToBestMatchedTime() {
        // 「经济量子」仅命中 cue 0 中「经济」1 个 token（弱匹配，未达强匹配阈值），回退最佳匹配时间 0
        MindmapParser.Node root = tree(node("经济量子", null));
        MindmapTimeGrounder.ground(root, CUES);
        assertEquals(0, root.getChildren().get(0).getT());
    }

    @Test
    void strongerMatchCorrectsExistingEvenWhenNearHasWeakHit() {
        // 「人工智能安全」t=20 附近 cue 20 命中 3/5，但 cue 10 全部命中（5/5）且更强 → 纠正到 10
        MindmapParser.Node root = tree(node("人工智能安全", 20));
        MindmapTimeGrounder.ground(root, CUES);
        assertEquals(10, root.getChildren().get(0).getT());
    }

    @Test
    void englishKeywordAndParaphraseMatchBySharedTokens() {
        MindmapParser.Node root = tree(node("AI safety", null), node("safety regulation", null));
        MindmapTimeGrounder.ground(root, CUES);
        assertEquals(30, root.getChildren().get(0).getT());
        assertEquals(30, root.getChildren().get(1).getT());
    }

    @Test
    void parentFallsBackToEarliestReliableChildAnchor() {
        MindmapParser.Node root = tree(node("全球经济", 0), node("安全风险", 10));
        MindmapTimeGrounder.ground(root, CUES);
        assertEquals(0, root.getT(), "根/父节点自身无匹配时取子节点最早可靠锚点");
        MindmapParser.Node parent = tree(node("全球经济", 0), node("安全风险", 10));
        parent.getChildren().add(node("中间父节点", null));
        parent.getChildren().get(2).setChildren(List.of(node("安全风险", 10), node("全球经济", 0)));
        MindmapTimeGrounder.ground(parent, CUES);
        MindmapParser.Node mid = parent.getChildren().get(2);
        // 中间父节点「中间父节点」无匹配，子节点最早锚点为 0
        assertEquals(0, mid.getT());
    }

    @Test
    void timestampBeyondDurationIsDiscardedThenReGrounded() {
        MindmapParser.Node root = tree(node("全球经济", 999));
        MindmapTimeGrounder.ground(root, CUES, 60.0);
        assertEquals(0, root.getChildren().get(0).getT());
    }
}