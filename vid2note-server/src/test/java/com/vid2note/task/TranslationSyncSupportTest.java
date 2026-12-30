package com.vid2note.task;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Markdown 块级拆分与同步基线指纹（#105）。 */
class TranslationSyncSupportTest {

    @Test
    void splitsByBlankLinesHeadingsAndKeepsFencedCodeAtomic() {
        String md = "## 摘要\n第一段\n继续第一段\n\n第二段\n\n```js\nconst a = 1;\n\nconst b = 2;\n```\n\n## 要点\n- 一\n- 二";
        List<String> blocks = TranslationSyncSupport.splitBlocks(md);
        assertEquals(List.of("## 摘要", "第一段\n继续第一段", "第二段", "```js\nconst a = 1;\n\nconst b = 2;\n```",
                "## 要点", "- 一\n- 二"), blocks);
    }

    @Test
    void blankAndNullProduceNoBlocks() {
        assertTrue(TranslationSyncSupport.splitBlocks(null).isEmpty());
        assertTrue(TranslationSyncSupport.splitBlocks("   \n\n ").isEmpty());
    }

    @Test
    void hashChangeDetectionAgainstBaseline() {
        List<String> b = TranslationSyncSupport.splitBlocks("## A\n\nx");
        List<String> h = TranslationSyncSupport.blockHashes(b);
        assertFalse(TranslationSyncSupport.changed(h, h));
        List<String> changed = TranslationSyncSupport.blockHashes(TranslationSyncSupport.splitBlocks("## A\n\ny"));
        assertTrue(TranslationSyncSupport.changed(changed, h));
        assertTrue(TranslationSyncSupport.changed(h, null));
    }
}