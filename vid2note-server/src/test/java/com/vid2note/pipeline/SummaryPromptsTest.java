package com.vid2note.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 总结提示词：
 * ① 时间标记（总结定位）格式开关：单点（默认）/ 时间段，内置模板 + 分段 map + 汇总 reduce 口径一致且互斥；
 * ② 2026-12-25 起内置两种模板（标准总结 / 灵活总结），不设字数上限/小节数/条数硬配额，以帮助读者理解内容为目标。
 * 内置模板的结构文案可被用户覆盖（设置→总结模板），时间标记要求必须始终由系统拼接。
 */
class SummaryPromptsTest {

    @Test
    void defaultIsSinglePoint() {
        String sys = SummaryPrompts.system(null, false);
        assertTrue(sys.contains("格式固定为单个时间点【分:秒】"), sys);
        assertTrue(sys.contains("不要写时间段/区间"), sys);
        assertFalse(sys.contains("起止区间【起始-结束】"), sys);
        assertTrue(sys.contains("【12:34】"), sys);
        assertTrue(sys.contains("## 摘要"), sys);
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
        assertFalse(sys.contains("## 摘要"), sys);
        assertTrue(sys.contains("格式固定为单个时间点【分:秒】"), sys);
        String range = SummaryPrompts.flexibleSystem("## 灵活覆盖", true);
        assertTrue(range.startsWith("## 灵活覆盖"), range);
        assertTrue(range.contains("格式固定为起止区间【起始-结束】"), range);
    }

    @Test
    void blankOverrideFallsBackToBuiltin() {
        // 覆盖文案为空白（理论不会出现，防御）：回退内置结构而不是输出空结构
        String sys = SummaryPrompts.system("   \n ", false);
        assertTrue(sys.contains("## 核心要点"), sys);
    }

    @Test
    void mapAndReduceFollowMode() {
        assertTrue(SummaryPrompts.chunkUserPrompt(1, 2, "00:00", "01:00", "文稿", false).contains("【分:秒】（或【时:分:秒】）"));
        assertTrue(SummaryPrompts.chunkUserPrompt(1, 2, "00:00", "01:00", "文稿", true).contains("【起始-结束】（或【时:分:秒-时:分:秒】）"));
        assertTrue(SummaryPrompts.reduceUserPrefix(false).contains("【分:秒】（或【时:分:秒】）"));
        assertTrue(SummaryPrompts.reduceUserPrefix(true).contains("【起始-结束】（或【时:分:秒-时:分:秒】）"));
    }

    @Test
    void standardTemplateStructureAndNoHardQuotas() {
        String d = SummaryPrompts.system(null, false);
        assertTrue(d.contains("## 摘要"), d);
        assertTrue(d.contains("## 核心要点"), d);
        assertTrue(d.contains("## 内容梳理"), d);
        assertFalse(d.contains("## 一句话主题"), d);
        assertFalse(d.contains("## 术语速查"), d);
        assertTrue(d.contains("读者没看过视频"), d);
        assertTrue(d.contains("（视频中未解释）"), d);
        // 不设数量/字数硬配额：不出现旧版「不超过 50 字」「3~5 条」「每条不超过 70 字」「20%」
        assertFalse(d.contains("不超过 50 字"), d);
        assertFalse(d.contains("3~5 条"), d);
        assertFalse(d.contains("不超过 70 字"), d);
        assertFalse(d.contains("20%"), d);
        assertFalse(d.contains("全文最多 3~5 处"), d);
        // 帮助读者理解的导向在结构文案开头写明
        assertTrue(d.contains("帮助没看过视频的读者快速、准确地理解视频内容"), d);
        assertTrue(d.contains("不预设条数"), d);
        assertTrue(d.contains("不预设节数"), d);
        // 多级标题：## / ### / #### 必需，允许更深到 #####/######；层级由内容决定，不凑层级、不设配额
        assertTrue(d.contains("`###` 小标题划分主题小节"), d);
        assertTrue(d.contains("`####` 继续展开"), d);
        assertTrue(d.contains("`#####`、`######`"), d);
        assertTrue(d.contains("标题层级由内容逻辑决定"), d);
        assertTrue(d.contains("不为凑层级造标题"), d);
        assertTrue(d.contains("层级逐级使用、不跳级"), d);
        assertFalse(d.contains("最多 3 层"), d);
        assertFalse(d.contains("固定 4 级"), d);
    }

    @Test
    void flexibleTemplateStructureAndNoHardQuotas() {
        String f = SummaryPrompts.flexibleSystem(null, false);
        assertTrue(f.contains("## 摘要"), f);
        assertTrue(f.contains("根据视频内容特点自行设计结构和主题标题"), f);
        assertFalse(f.contains("## 一句话结论"), f);
        assertFalse(f.contains("2~4 个主题小节"), f);
        assertFalse(f.contains("不超过 50 字"), f);
        assertFalse(f.contains("不超过 70 字"), f);
        assertFalse(f.contains("20%"), f);
        assertTrue(f.contains("不预设节数"), f);
        assertTrue(f.contains("有实质内容的主题都要覆盖"), f);
        // 灵活总结同样支持多级标题（## 主题 / ### 子主题 / #### 更细 / ##### & ######）
        assertTrue(f.contains("用 `##` 作为主要主题标题"), f);
        assertTrue(f.contains("用 `###`"), f);
        assertTrue(f.contains("`####`"), f);
        assertTrue(f.contains("`#####`、`######`"), f);
        assertTrue(f.contains("标题层级由内容逻辑决定"), f);
        assertTrue(f.contains("不为凑层级造标题"), f);
        assertFalse(f.contains("最多 3 层"), f);

        String custom = SummaryPrompts.customSystem("按主题分三节", false);
        assertTrue(custom.contains("读者没看过视频"), custom);
        assertTrue(custom.contains("（视频中未解释）"), custom);
    }

    @Test
    void qualityRuleReplacesHardLengthQuota() {
        String q = SummaryPrompts.qualityRule();
        assertTrue(q.contains("不设字数上限"), q);
        assertTrue(q.contains("帮助没看过视频的读者快速、准确地理解内容"), q);
        assertTrue(q.contains("不要为凑长度写空话"), q);
        assertTrue(q.contains("不得删掉理解视频所必需的信息"), q);
        assertFalse(q.contains("400~600"), q);
        assertFalse(q.contains("600~900"), q);
        assertFalse(q.contains("900~1200"), q);
        assertFalse(q.contains("宁少勿多"), q);
        assertFalse(q.contains("严格控制在"), q);
    }

    @Test
    void mapReduceNoHardQuotas() {
        String chunk = SummaryPrompts.chunkUserPrompt(1, 3, "00:00", "02:00", "文稿", false);
        assertFalse(chunk.contains("1~4 个要点"), chunk);
        assertFalse(chunk.contains("最多 4 条"), chunk);
        assertFalse(chunk.contains("不超过 40 字"), chunk);
        assertTrue(chunk.contains("内容少就少写，内容多就按需多写"), chunk);
        String reduce = SummaryPrompts.reduceUserPrefix(false);
        assertFalse(reduce.contains("400~600"), reduce);
        assertTrue(reduce.contains("严格遵循系统提示词规定的结构、目标与术语要求"), reduce);
    }

    @Test
    void mapReducePromptsPreserveHierarchy() {
        String mapSys = SummaryPrompts.chunkSystemPrompt(false, false);
        assertTrue(mapSys.contains("按给定文稿段落的逻辑主题整理"), mapSys);
        assertTrue(mapSys.contains("相邻段之间有少量重叠"), mapSys);
        assertTrue(mapSys.contains("重叠内容不要重复列点"), mapSys);
        assertTrue(mapSys.contains("保留主题层级"), mapSys);
        assertTrue(mapSys.contains("### / ####"), mapSys);
        assertTrue(mapSys.contains("不必硬造标题"), mapSys);
        assertTrue(mapSys.contains("不预设配额"), mapSys);
        assertFalse(mapSys.contains("说话人N"), mapSys);
        String mapSysRange = SummaryPrompts.chunkSystemPrompt(true, true);
        assertTrue(mapSysRange.contains("起始-结束"), mapSysRange);
        assertTrue(mapSysRange.contains("说话人N"), mapSysRange);

        String chunk = SummaryPrompts.chunkUserPrompt(1, 3, "00:00", "02:00", "文稿", false);
        assertTrue(chunk.contains("第 1/3 段（覆盖 00:00–02:00）"), chunk);
        assertTrue(chunk.contains("相邻段重叠内容不要重复列点"), chunk);
        assertTrue(chunk.contains("逻辑主题"), chunk);
        assertTrue(chunk.contains("Markdown 小标题（### / ####）保留主题层级"), chunk);
        assertTrue(chunk.contains("不必硬造标题"), chunk);
        assertTrue(chunk.contains("不预设配额"), chunk);

        String reduce = SummaryPrompts.reduceUserPrefix(false);
        assertTrue(reduce.contains("分段要点可能带有主题小标题层级"), reduce);
        assertTrue(reduce.contains("相邻段重叠处的重复要点请合并去重"), reduce);
        assertTrue(reduce.contains("参考分段要点的主题关系进行合并与重构"), reduce);
        assertTrue(reduce.contains("不要把「第 x 段要点」等分段标题带进总结"), reduce);
        assertTrue(reduce.contains("不要把多级主题压平为单层列表"), reduce);

        String compress = SummaryPrompts.reduceCompressSystem();
        assertTrue(compress.contains("保留原要点的主题分组与标题层级"), compress);
        assertTrue(compress.contains("相邻段重叠处的重复要点请合并去重"), compress);
        assertTrue(compress.contains("### / ####"), compress);
        assertTrue(compress.contains("不要把多级主题压平为单层列表"), compress);
        assertTrue(compress.contains("不预设条数"), compress);
        assertFalse(compress.contains("只输出要点列表本身"), compress);
        assertFalse(compress.contains("1~4"), compress);
        assertFalse(compress.contains("不超过 40 字"), compress);
    }

    @Test
    void outputLanguageRuleTemplatePriorityAndNoHardcodedChinese() {
        com.vid2note.user.UserSetting en = new com.vid2note.user.UserSetting();
        en.setLearnNativeLang("en");
        String rule = SummaryLanguageSupport.outputLanguageRule(en);
        String standard = SummaryPrompts.system(null, false, rule);
        assertTrue(standard.contains(rule), standard);
        assertTrue(standard.contains("默认使用English输出"), standard);
        assertTrue(standard.contains("若提供的模板明确指定了输出语言，则以模板指定的语言为准"), standard);
        assertTrue(standard.contains("不要照搬中文占位标题"), standard);

        String flexible = SummaryPrompts.flexibleSystem(null, false, rule);
        assertTrue(flexible.contains(rule), flexible);
        String custom = SummaryPrompts.customSystem("按主题分三节", false, rule);
        assertFalse(custom.contains("输出中文总结"), custom);
        assertTrue(custom.contains(rule), custom);

        // 分段 map / 批压缩系统提示词都带同一语言规则（避免中间阶段语言不一致）
        assertTrue(SummaryPrompts.chunkSystemPrompt(false, false, rule).contains(rule));
        assertTrue(SummaryPrompts.chunkSystemPrompt(true, true, rule).contains(rule));
        assertTrue(SummaryPrompts.reduceCompressSystem(rule).contains(rule));
    }

    @Test
    void cleanSummaryOutputStripsOptionalHeadingSuffixOnly() {
        String raw = """
                ## 摘要
                总结结论。

                ## 核心要点
                - 要点一

                ## 值得记住的细节（可选）
                - 细节一

                ## 术语速查 (可选)
                - 术语：解释（可选说明保留在正文）

                ### 补充【可选】
                - 内容
                ## 可选方案
                - 标题开头写「可选」的小节不要动
                """;
        String cleaned = SummaryPrompts.cleanSummaryOutput(raw);
        assertTrue(cleaned.contains("## 值得记住的细节\n"), cleaned);
        assertTrue(cleaned.contains("## 术语速查\n"), cleaned);
        assertTrue(cleaned.contains("### 补充\n"), cleaned);
        assertTrue(cleaned.contains("（可选说明保留在正文）"), cleaned);
        assertTrue(cleaned.contains("## 可选方案\n"), cleaned);
        assertFalse(cleaned.contains("细节（可选）"), cleaned);
        assertFalse(cleaned.contains("术语速查 (可选)"), cleaned);
        assertFalse(cleaned.contains("补充【可选】"), cleaned);
        assertTrue(SummaryPrompts.cleanSummaryOutput(null) == null);
    }
}
