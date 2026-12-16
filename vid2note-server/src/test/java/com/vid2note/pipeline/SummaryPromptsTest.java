package com.vid2note.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 总结提示词的时间标记（总结定位）格式开关：单点（默认）/ 时间段，
 * 三条模板 + 分段 map + 汇总 reduce 必须口径一致且互斥。
 * 内置默认/灵活模板的结构文案可被用户覆盖（设置→总结模板），时间标记要求必须始终由系统拼接。
 */
class SummaryPromptsTest {

    @Test
    void defaultIsSinglePoint() {
        String sys = SummaryPrompts.system(null, false);
        assertTrue(sys.contains("格式固定为单个时间点【分:秒】"), sys);
        assertTrue(sys.contains("不要写时间段/区间"), sys);
        assertFalse(sys.contains("起止区间【起始-结束】"), sys);
        assertTrue(sys.contains("【12:34】"), sys);
        assertTrue(sys.contains("## 一句话主题"), sys);
    }

    @Test
    void rangeModeAsksForRange() {
        String sys = SummaryPrompts.system(null, true);
        assertTrue(sys.contains("格式固定为起止区间【起始-结束】"), sys);
        assertTrue(sys.contains("【12:34-13:20】"), sys);
        assertTrue(sys.contains("不要只写单个时间点"), sys);
    }

    @Test
    void flexibleAndCustomFollowMode() {
        assertTrue(SummaryPrompts.flexibleSystem(null, false).contains("单个时间点"));
        assertTrue(SummaryPrompts.flexibleSystem(null, true).contains("起止区间"));
        String custom = SummaryPrompts.customSystem("按主题分三节", false);
        assertTrue(custom.contains("单个时间点"), custom);
        assertTrue(custom.contains("按主题分三节"), custom);
        assertTrue(SummaryPrompts.customSystem("按主题分三节", true).contains("起止区间"));
    }

    @Test
    void overrideReplacesStructureButKeepsTsRule() {
        // 用户修改内置模板：结构用覆盖文案，时间标记要求仍按设置追加（切换单点/时间段对修改过的模板同样生效）
        String sys = SummaryPrompts.system("## 自定义小节", false);
        assertTrue(sys.startsWith("## 自定义小节"), sys);
        assertFalse(sys.contains("## 一句话主题"), sys);
        assertTrue(sys.contains("格式固定为单个时间点【分:秒】"), sys);
        String range = SummaryPrompts.flexibleSystem("## 灵活覆盖", true);
        assertTrue(range.startsWith("## 灵活覆盖"), range);
        assertTrue(range.contains("格式固定为起止区间【起始-结束】"), range);
    }

    @Test
    void blankOverrideFallsBackToBuiltin() {
        // 覆盖文案为空白（理论不会出现，防御）：回退内置结构而不是输出空结构
        String sys = SummaryPrompts.system("   \n ", false);
        assertTrue(sys.contains("## 一句话主题"), sys);
    }

    @Test
    void mapAndReduceFollowMode() {
        assertTrue(SummaryPrompts.chunkUserPrompt(1, 2, "文稿", false).contains("【分:秒】（或【时:分:秒】）"));
        assertTrue(SummaryPrompts.chunkUserPrompt(1, 2, "文稿", true).contains("【起始-结束】（或【时:分:秒-时:分:秒】）"));
        assertTrue(SummaryPrompts.reduceUserPrefix(false).contains("【分:秒】（或【时:分:秒】）"));
        assertTrue(SummaryPrompts.reduceUserPrefix(true).contains("【起始-结束】（或【时:分:秒-时:分:秒】）"));
    }
}
